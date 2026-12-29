package com.ordermanagement.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Translates Heroku-managed add-on environment variables ({@code DATABASE_URL},
 * {@code REDIS_TLS_URL} / {@code REDIS_URL}, and {@code CLOUDAMQP_URL}) into
 * standard Spring Boot datasource, Redis, and RabbitMQ properties before the
 * application context initializes.
 *
 * <p>Activates only when Heroku add-on URLs are present; local dev, Docker Compose,
 * and Testcontainers runs are completely unaffected.
 */
public class HerokuEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Map<String, Object> overrides = buildHerokuOverrides(environment::getProperty);
        if (!overrides.isEmpty()) {
            environment.getPropertySources().addFirst(new MapPropertySource("herokuEnvOverrides", overrides));
        }
    }

    static Map<String, Object> buildHerokuOverrides(Function<String, String> env) {
        Map<String, Object> props = new LinkedHashMap<>();

        String jdbcUrl = env.apply("JDBC_DATABASE_URL");
        String databaseUrl = env.apply("DATABASE_URL");
        String dbHost = env.apply("DB_HOST");

        if (isBlank(jdbcUrl) && isBlank(dbHost) && !isBlank(databaseUrl)
                && (databaseUrl.startsWith("postgres://") || databaseUrl.startsWith("postgresql://"))) {
            URI uri = URI.create(databaseUrl.trim());
            int port = uri.getPort() > 0 ? uri.getPort() : 5432;
            String path = uri.getPath() != null ? uri.getPath() : "";
            String query = uri.getQuery();
            String finalQuery;
            if (isBlank(query)) {
                finalQuery = "sslmode=require";
            } else if (query.contains("sslmode=")) {
                finalQuery = query;
            } else {
                finalQuery = query + "&sslmode=require";
            }
            props.put("spring.datasource.url",
                    "jdbc:postgresql://" + uri.getHost() + ":" + port + path + "?" + finalQuery);

            if (!isBlank(uri.getRawUserInfo())) {
                String[] parts = uri.getRawUserInfo().split(":", 2);
                props.put("spring.datasource.username", decode(parts[0]));
                if (parts.length > 1) {
                    props.put("spring.datasource.password", decode(parts[1]));
                }
            }
        }

        String redisUrl = firstNonBlank(env.apply("REDIS_TLS_URL"), env.apply("REDIS_URL"));
        if (!isBlank(redisUrl)) {
            String trimmed = redisUrl.trim();
            props.put("spring.data.redis.url", trimmed);
            if (trimmed.startsWith("rediss://")) {
                // Heroku Key-Value Store / Redis TLS uses self-signed certificates
                props.put("app.redis.insecure-ssl", "true");
            }
        }

        String amqpUrl = firstNonBlank(env.apply("CLOUDAMQP_URL"), env.apply("RABBITMQ_URL"));
        if (!isBlank(amqpUrl)) {
            props.put("spring.rabbitmq.addresses", amqpUrl.trim());
        }

        return props;
    }

    private static String firstNonBlank(String a, String b) {
        return !isBlank(a) ? a : (!isBlank(b) ? b : null);
    }

    private static boolean isBlank(String val) {
        return val == null || val.isBlank();
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }
}
