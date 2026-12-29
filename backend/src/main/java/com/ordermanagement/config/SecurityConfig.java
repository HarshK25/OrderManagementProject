package com.ordermanagement.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ordermanagement.auth.filter.JwtAuthenticationFilter;
import com.ordermanagement.common.dto.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * Full stateless JWT security configuration.
 *
 * Public endpoints (no token required):
 *  POST /api/auth/**                — register, login, refresh
 *  GET  /api/products/**            — product catalogue
 *  GET  /api/categories/**          — category list
 *  GET  /api/test/**                — dev-only exception test endpoints
 *  GET  /actuator/**                — health, metrics
 *  GET  /swagger-ui.html, /api-docs — API docs
 *
 * Protected endpoints:
 *  /api/admin/**  → ROLE_ADMIN only
 *  Everything else → any authenticated user
 *
 * 401 and 403 responses are JSON (not HTML redirects) via custom entry points.
 *
 * CORS: configured for the Vite dev server (http://localhost:5173) and
 * any additional origins listed in app.cors.allowed-origins.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity           // enables @PreAuthorize on service/controller methods
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthFilter;
    private final RateLimitFilter rateLimitFilter;
    private final UserDetailsService userDetailsService;
    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;
    private final Environment environment;

    // ── Filter Chain ──────────────────────────────────────────────────

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .csrf(csrf -> csrf.disable())
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .headers(headers -> headers
                .contentTypeOptions(Customizer.withDefaults())
                .frameOptions(frame -> frame.deny())
                .referrerPolicy(referrer -> referrer.policy(
                        ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                .contentSecurityPolicy(csp -> csp.policyDirectives(
                        "default-src 'self'; " +
                        "script-src 'self' https://checkout.razorpay.com; " +
                        "style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; " +
                        "font-src 'self' data: https://fonts.gstatic.com; " +
                        "img-src 'self' data: https:; " +
                        "connect-src 'self' https://api.razorpay.com https://lumberjack.razorpay.com; " +
                        "frame-src https://api.razorpay.com https://checkout.razorpay.com; " +
                        "frame-ancestors 'none'; object-src 'none'"))
                .permissionsPolicy(permissions -> permissions.policy(
                        "geolocation=(), microphone=(), camera=()"))
            )
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))

            // ── Custom 401 / 403 JSON responses ─────────────────────
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint((request, response, authException) -> {
                    response.setStatus(401);
                    response.setContentType("application/json;charset=UTF-8");
                    ErrorResponse err = ErrorResponse.of(401, "UNAUTHORIZED",
                            "Authentication required", request.getRequestURI());
                    response.getWriter().write(objectMapper.writeValueAsString(err));
                })
                .accessDeniedHandler((request, response, accessDeniedException) -> {
                    response.setStatus(403);
                    response.setContentType("application/json;charset=UTF-8");
                    ErrorResponse err = ErrorResponse.of(403, "ACCESS_DENIED",
                            "You do not have permission to access this resource",
                            request.getRequestURI());
                    response.getWriter().write(objectMapper.writeValueAsString(err));
                })
            )

            // ── Route authorization ───────────────────────────────────
            .authorizeHttpRequests(auth -> {
                // Public auth endpoints
                auth.requestMatchers("/api/auth/**").permitAll();

                // Public read-only catalogue
                auth.requestMatchers(HttpMethod.GET, "/api/products/**").permitAll();
                auth.requestMatchers(HttpMethod.GET, "/api/categories/**").permitAll();

                // Public chatbot — no login required
                auth.requestMatchers("/api/chat/**").permitAll();

                // Razorpay server-to-server webhook (verified via X-Razorpay-Signature HMAC)
                auth.requestMatchers(HttpMethod.POST, "/api/payments/webhook").permitAll();

                // Developer test endpoints (permitted only in dev profile)
                if (environment.acceptsProfiles(Profiles.of("dev"))) {
                    auth.requestMatchers("/api/test/**").permitAll();
                } else {
                    auth.requestMatchers("/api/test/**").denyAll();
                }

                // Actuator + API docs
                auth.requestMatchers("/actuator/**").permitAll();
                auth.requestMatchers("/swagger-ui/**", "/swagger-ui.html", "/api-docs/**").permitAll();

                // Bundled React SPA static assets & client-side GET routes (Heroku single-dyno mode)
                auth.requestMatchers(request -> {
                    if (!HttpMethod.GET.matches(request.getMethod())) {
                        return false;
                    }
                    String uri = request.getRequestURI();
                    return !uri.equals("/api")
                            && !uri.startsWith("/api/")
                            && !uri.startsWith("/actuator")
                            && !uri.startsWith("/swagger-ui")
                            && !uri.startsWith("/api-docs");
                }).permitAll();

                // Admin-only area
                auth.requestMatchers("/api/admin/**").hasRole("ADMIN");

                // Everything else requires authentication
                auth.anyRequest().authenticated();
            })

            // ── Rate limit before JWT auth, JWT before UsernamePasswordAuthenticationFilter ──
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(rateLimitFilter, JwtAuthenticationFilter.class)

            .authenticationProvider(authenticationProvider());

        return http.build();
    }

    // ── Authentication beans ──────────────────────────────────────────

    @Bean
    public AuthenticationProvider authenticationProvider() {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider();
        provider.setUserDetailsService(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder());
        return provider;
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config)
            throws Exception {
        return config.getAuthenticationManager();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    // ── CORS ──────────────────────────────────────────────────────────

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();

        // Allowed origins from app.cors.allowed-origins (default: Vite dev server)
        List<String> origins = appProperties.getCors().getAllowedOrigins();
        config.setAllowedOrigins(origins);

        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "Idempotency-Key"));
        config.setExposedHeaders(List.of("Authorization", "X-RateLimit-Remaining", "Retry-After"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
