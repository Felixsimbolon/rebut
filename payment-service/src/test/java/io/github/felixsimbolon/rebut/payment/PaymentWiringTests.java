package io.github.felixsimbolon.rebut.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

/**
 * The whole application context with nothing to connect to: every bean finds what it needs and the settings bind, or
 * this fails. Needs no Docker, unlike the other context tests. Ports are closed ones and nothing that talks to a
 * server at startup is switched on.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:1/payment_db",
        "spring.flyway.enabled=false",
        "spring.kafka.bootstrap-servers=localhost:1",
        "spring.kafka.admin.auto-create=false",
        "spring.kafka.listener.auto-startup=false",
        "spring.rabbitmq.port=1",
        "spring.rabbitmq.listener.simple.auto-startup=false",
        "payment.safety-net.enabled=false",
        "payment.payout.first-delay=7s"
})
@DirtiesContext
class PaymentWiringTests {

    @Autowired
    PaymentProperties properties;

    @Test
    void theContextStartsAndThePayoutRetrySettingsAreBound() {
        assertThat(properties.payout().firstDelay()).isEqualTo(Duration.ofSeconds(7));
    }
}
