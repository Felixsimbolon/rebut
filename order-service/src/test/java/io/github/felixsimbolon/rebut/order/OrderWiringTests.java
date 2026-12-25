package io.github.felixsimbolon.rebut.order;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.order.orders.StatusPushProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

/**
 * The whole application context with nothing to connect to: every bean finds what it needs and every settings type is
 * registered, or this fails. Needs no Docker, unlike the other context tests. Ports are closed ones and nothing that
 * talks to a server at startup is switched on.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:1/order_db",
        "spring.flyway.enabled=false",
        "spring.kafka.bootstrap-servers=localhost:1",
        "spring.kafka.admin.auto-create=false",
        "spring.kafka.listener.auto-startup=false",
        "spring.data.redis.port=1",
        "spring.rabbitmq.port=1",
        "order.status-push.queue-capacity=7"
})
// Closed afterwards: its scheduled tasks would keep trying the closed ports while the other tests run.
@DirtiesContext
class OrderWiringTests {

    @Autowired
    StatusPushProperties statusPush;

    @Test
    void theContextStartsAndTheStatusPushSettingsAreBound() {
        assertThat(statusPush.queueCapacity()).isEqualTo(7);
    }
}
