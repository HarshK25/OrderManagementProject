package com.ordermanagement.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ordermanagement.common.dto.ErrorResponse;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.redis.lettuce.cas.LettuceBasedProxyManager;
import io.lettuce.core.AbstractRedisClient;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Distributed token-bucket rate limiter backed by Bucket4j + Redis (Lettuce)
 * with graceful in-memory fallback when Redis is unavailable.
 *
 * <p>Protects sensitive authentication endpoints (login, register, OTP, password reset)
 * and the public AI chatbot endpoint against brute-force attacks and quota abuse.
 */
@Component
@Slf4j
public class RateLimitFilter extends OncePerRequestFilter {

    private static final String KEY_PREFIX = "oms:ratelimit:";
    private static final Set<String> AUTH_RATE_LIMITED_PATHS = Set.of(
            "/api/auth/login",
            "/api/auth/register",
            "/api/auth/register/send-otp",
            "/api/auth/forgot-password"
    );

    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<RedisConnectionFactory> connectionFactoryProvider;

    private final ConcurrentHashMap<String, Bucket> localFallbackBuckets = new ConcurrentHashMap<>();
    private volatile ProxyManager<String> redisProxyManager;
    private volatile StatefulRedisConnection<String, byte[]> redisConnection;
    private volatile boolean redisInitAttempted = false;

    public RateLimitFilter(
            AppProperties appProperties,
            ObjectMapper objectMapper,
            ObjectProvider<RedisConnectionFactory> connectionFactoryProvider) {
        this.appProperties = appProperties;
        this.objectMapper = objectMapper;
        this.connectionFactoryProvider = connectionFactoryProvider;
    }

    @PreDestroy
    public void destroy() {
        StatefulRedisConnection<String, byte[]> conn = this.redisConnection;
        if (conn != null) {
            try {
                conn.close();
            } catch (Exception e) {
                log.debug("Error closing Bucket4j Redis connection: {}", e.getMessage());
            }
        }
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        if (!appProperties.getRateLimit().isEnabled() || !"POST".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }

        String path = request.getRequestURI();
        String bucketGroup;
        int requestsPerMinute;

        if ("/api/chat/message".equals(path)) {
            bucketGroup = "chat";
            requestsPerMinute = Math.max(1, appProperties.getRateLimit().getChatRequestsPerMinute());
        } else if (AUTH_RATE_LIMITED_PATHS.contains(path)) {
            bucketGroup = "auth";
            requestsPerMinute = Math.max(1, appProperties.getRateLimit().getAuthRequestsPerMinute());
        } else {
            filterChain.doFilter(request, response);
            return;
        }

        String clientIp = resolveClientIp(request);
        String key = KEY_PREFIX + bucketGroup + ":" + clientIp;

        ConsumptionProbe probe = consumeToken(key, requestsPerMinute);
        if (probe.isConsumed()) {
            response.setHeader("X-RateLimit-Remaining", String.valueOf(probe.getRemainingTokens()));
            filterChain.doFilter(request, response);
            return;
        }

        long retryAfterSeconds = Math.max(1L,
                TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()) + 1L);

        log.warn("Rate limit exceeded for {} on path {}", clientIp, path);

        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader("Retry-After", String.valueOf(retryAfterSeconds));
        response.setHeader("X-RateLimit-Remaining", "0");

        ErrorResponse err = ErrorResponse.of(
                HttpStatus.TOO_MANY_REQUESTS.value(),
                "TOO_MANY_REQUESTS",
                "Too many requests. Please wait " + retryAfterSeconds + " seconds before retrying.",
                path);
        response.getWriter().write(objectMapper.writeValueAsString(err));
    }

    private ConsumptionProbe consumeToken(String key, int requestsPerMinute) {
        ProxyManager<String> proxyManager = getOrInitRedisProxyManager();
        Supplier<BucketConfiguration> configSupplier = () -> BucketConfiguration.builder()
                .addLimit(Bandwidth.builder()
                        .capacity(requestsPerMinute)
                        .refillGreedy(requestsPerMinute, Duration.ofMinutes(1))
                        .build())
                .build();

        if (proxyManager != null) {
            try {
                Bucket bucket = proxyManager.builder().build(key, configSupplier);
                return bucket.tryConsumeAndReturnRemaining(1);
            } catch (Exception e) {
                log.warn("Redis rate limit failed ({}), falling back to in-memory bucket", e.getMessage());
            }
        }

        Bucket localBucket = localFallbackBuckets.computeIfAbsent(key,
                k -> Bucket.builder()
                        .addLimit(Bandwidth.builder()
                                .capacity(requestsPerMinute)
                                .refillGreedy(requestsPerMinute, Duration.ofMinutes(1))
                                .build())
                        .build());
        return localBucket.tryConsumeAndReturnRemaining(1);
    }

    private ProxyManager<String> getOrInitRedisProxyManager() {
        if (redisProxyManager != null) {
            return redisProxyManager;
        }
        if (redisInitAttempted) {
            return null;
        }
        synchronized (this) {
            if (redisProxyManager != null) {
                return redisProxyManager;
            }
            if (redisInitAttempted) {
                return null;
            }
            redisInitAttempted = true;
            try {
                RedisConnectionFactory factory = connectionFactoryProvider.getIfAvailable();
                if (factory instanceof LettuceConnectionFactory lettuceFactory) {
                    AbstractRedisClient nativeClient = lettuceFactory.getNativeClient();
                    if (nativeClient instanceof RedisClient redisClient) {
                        this.redisConnection = redisClient.connect(
                                RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE));
                        this.redisProxyManager = LettuceBasedProxyManager.builderFor(this.redisConnection)
                                .withExpirationStrategy(
                                        ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(
                                                Duration.ofMinutes(5)))
                                .build();
                        log.info("Initialized distributed Bucket4j rate limiter with Redis");
                        return this.redisProxyManager;
                    }
                }
            } catch (Exception e) {
                log.warn("Could not initialize Redis Bucket4j ProxyManager ({}), using local fallback",
                        e.getMessage());
            }
            return null;
        }
    }

    private String resolveClientIp(HttpServletRequest request) {
        String forwardedFor = request.getHeader("X-Forwarded-For");
        if (forwardedFor != null && !forwardedFor.isBlank()) {
            return forwardedFor.split(",")[0].trim();
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return request.getRemoteAddr() != null ? request.getRemoteAddr() : "unknown";
    }
}
