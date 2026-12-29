package com.ordermanagement.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class HerokuEnvironmentPostProcessorTest {

    @Test
    @DisplayName("Translates DATABASE_URL, REDIS_TLS_URL, and CLOUDAMQP_URL into Spring Boot properties")
    void buildHerokuOverrides_translatesAllAddonUrls() {
        Map<String, String> herokuEnv = Map.of(
                "DATABASE_URL", "postgres://huser:h%40pass@ec2-1-2-3.compute.amazonaws.com:5432/d9abc",
                "REDIS_TLS_URL", "rediss://:rpass@ec2-redis.compute.amazonaws.com:6380",
                "CLOUDAMQP_URL", "amqps://quser:qpass@fish.rmq.cloudamqp.com/quser"
        );

        Map<String, Object> result = HerokuEnvironmentPostProcessor.buildHerokuOverrides(herokuEnv::get);

        assertThat(result).containsEntry("spring.datasource.url",
                "jdbc:postgresql://ec2-1-2-3.compute.amazonaws.com:5432/d9abc?sslmode=require");
        assertThat(result).containsEntry("spring.datasource.username", "huser");
        assertThat(result).containsEntry("spring.datasource.password", "h@pass");
        assertThat(result).containsEntry("spring.data.redis.url",
                "rediss://:rpass@ec2-redis.compute.amazonaws.com:6380");
        assertThat(result).containsEntry("app.redis.insecure-ssl", "true");
        assertThat(result).containsEntry("spring.rabbitmq.addresses",
                "amqps://quser:qpass@fish.rmq.cloudamqp.com/quser");
    }

    @Test
    @DisplayName("Leaves local and Docker Compose config untouched when Heroku URLs are absent")
    void buildHerokuOverrides_noHerokuVars_returnsEmpty() {
        Map<String, String> localEnv = Map.of("DB_HOST", "localhost", "DB_PORT", "5432");

        Map<String, Object> result = HerokuEnvironmentPostProcessor.buildHerokuOverrides(localEnv::get);

        assertThat(result).isEmpty();
    }
}
