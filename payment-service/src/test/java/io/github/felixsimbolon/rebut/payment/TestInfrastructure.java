package io.github.felixsimbolon.rebut.payment;

import java.time.Instant;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/** One of each container, the stub bank and a clock tests can move, shared by every test class through the context cache. */
@TestConfiguration(proxyBeanMethods = false)
public class TestInfrastructure {

    public static final Instant START = Instant.parse("2026-12-01T10:00:00Z");

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:18.7");
    }

    @Bean
    @ServiceConnection
    KafkaContainer kafka() {
        return new KafkaContainer("apache/kafka:4.4.0");
    }

    @Bean
    @ServiceConnection
    RabbitMQContainer rabbit() {
        return new RabbitMQContainer("rabbitmq:4.3.7-management");
    }

    @Bean(destroyMethod = "close")
    StubBank stubBank() {
        return new StubBank();
    }

    @Bean
    DynamicPropertyRegistrar bankUrl(StubBank bank) {
        return registry -> registry.add("payment.bank.url", bank::url);
    }

    @Bean
    @Primary
    MutableClock testClock() {
        return new MutableClock(START);
    }
}
