package com.ordermanagement.support;

import com.ordermanagement.payment.service.RazorpayGateway;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

import static org.mockito.Mockito.when;

/**
 * Shared singleton Testcontainers harness (PostgreSQL 16, Redis 7, RabbitMQ 3.13)
 * reused across all integration test classes in the same JVM for fast CI runs.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class AbstractIntegrationTest {

    protected static final String TEST_RZP_KEY_ID = "rzp_test_integration";
    protected static final String TEST_RZP_SECRET = "test_razorpay_secret_key_123456";
    protected static final String TEST_WEBHOOK_SECRET = "whsec_test_integration_secret_123";

    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                    .withDatabaseName("orderdb_test")
                    .withUsername("testuser")
                    .withPassword("testpass");

    static final RabbitMQContainer RABBITMQ =
            new RabbitMQContainer(DockerImageName.parse("rabbitmq:3.13-management-alpine"));

    @SuppressWarnings("resource")
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                    .withExposedPorts(6379);

    static {
        POSTGRES.start();
        RABBITMQ.start();
        REDIS.start();
    }

    @MockBean
    protected JavaMailSenderImpl mailSender;

    @MockBean
    protected RazorpayGateway razorpayGateway;

    @BeforeEach
    void stubMailMessageFactory() {
        when(mailSender.createMimeMessage()).thenAnswer(inv -> new MimeMessage((Session) null));
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);

        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));

        registry.add("spring.rabbitmq.host", RABBITMQ::getHost);
        registry.add("spring.rabbitmq.port", RABBITMQ::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBITMQ::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBITMQ::getAdminPassword);

        registry.add("app.jwt.secret",
                () -> "IntegrationTestJwtSecretKeyThatIsDefinitelyLongEnoughForHS512SigningAlgorithm64BytesPlus");
        registry.add("app.razorpay.key-id", () -> TEST_RZP_KEY_ID);
        registry.add("app.razorpay.key-secret", () -> TEST_RZP_SECRET);
        registry.add("app.razorpay.webhook-secret", () -> TEST_WEBHOOK_SECRET);
        registry.add("app.payment.reconcile-interval-ms", () -> 600_000L);
        // Short 1.5s TTL so RabbitMQ delay-queue expiry can be tested end-to-end quickly
        registry.add("app.payment.window-minutes", () -> 1);
        registry.add("app.payment.window-ms", () -> 1500L);
        registry.add("app.admin.seed-email", () -> "ci-admin@ordermanagement.com");
        registry.add("app.admin.seed-password", () -> "CiAdmin@12345");
        registry.add("app.admin.seed-name", () -> "CI Admin");
        registry.add("management.health.mail.enabled", () -> "false");
    }
}
