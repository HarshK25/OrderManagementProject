package com.ordermanagement.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Binds every property under the {@code app.*} namespace from application.yml.
 * Keeps all custom configuration in one type-safe place instead of scattered @Value annotations.
 */
@Configuration
@ConfigurationProperties(prefix = "app")
@Getter
@Setter
public class AppProperties {

    private Jwt jwt = new Jwt();
    private Payment payment = new Payment();
    private Razorpay razorpay = new Razorpay();
    private Admin admin = new Admin();
    private Cors cors = new Cors();
    private Groq groq = new Groq();
    private RateLimit rateLimit = new RateLimit();
    private Auth auth = new Auth();

    @Getter @Setter
    public static class Jwt {
        private String secret;
        private long accessTokenExpiryMs;
        private int refreshTokenExpiryDays;
    }

    @Getter @Setter
    public static class Payment {
        private int windowMinutes;
        /** Optional millisecond override (primarily for integration tests). */
        private long windowMs;
        private long reconcileIntervalMs = 120_000L;
        private long reconcileMinAgeSeconds = 120L;

        public long resolveWindowMs() {
            return windowMs > 0 ? windowMs : (long) windowMinutes * 60_000L;
        }
    }

    @Getter @Setter
    public static class Razorpay {
        private String keyId;
        private String keySecret;
        private String webhookSecret;
    }

    @Getter @Setter
    public static class Admin {
        private String seedEmail;
        private String seedPassword;
        private String seedName;
    }

    @Getter @Setter
    public static class Cors {
        private List<String> allowedOrigins = List.of("http://localhost:5173");
    }

    @Getter @Setter
    public static class Groq {
        private String apiKey;
        private String model = "llama-3.3-70b-versatile";
        private int maxTokens = 300;
        private double temperature = 0.7;
    }

    @Getter @Setter
    public static class RateLimit {
        private boolean enabled = true;
        private int authRequestsPerMinute = 10;
        private int chatRequestsPerMinute = 15;
    }

    @Getter @Setter
    public static class Auth {
        private int maxFailedAttempts = 5;
        private int lockoutMinutes = 15;
    }
}
