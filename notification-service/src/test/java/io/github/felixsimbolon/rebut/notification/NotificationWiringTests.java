package io.github.felixsimbolon.rebut.notification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.annotation.DirtiesContext;

/**
 * The whole application context with nothing to connect to: every bean finds what it needs, or this fails. Needs no
 * Docker, unlike the other context tests. Ports are closed ones and the job listener is not started.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:1/notification_db",
        "spring.flyway.enabled=false",
        "spring.rabbitmq.port=1",
        "spring.rabbitmq.listener.simple.auto-startup=false",
        "spring.mail.port=1"
})
@DirtiesContext
class NotificationWiringTests {

    @Autowired
    ApplicationContext context;

    @Test
    void theContextStarts() {
        assertThat(context.getId()).isNotBlank();
    }
}
