package io.github.felixsimbolon.rebut.notification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@NotificationTest
class NotificationApplicationTests {

    @Autowired
    MockMvcTester mvc;

    @Test
    void healthIsUpWithTheDatabaseReachable() {
        MvcTestResult health = mvc.get().uri("/actuator/health").exchange();

        assertThat(health).hasStatusOk();
        assertThat(health).bodyJson().extractingPath("$.status").isEqualTo("UP");
        assertThat(health).bodyJson().extractingPath("$.components.db.status").isEqualTo("UP");
    }

    @Test
    void prometheusServesTheNotificationCounters() {
        MvcTestResult scrape = mvc.get().uri("/actuator/prometheus").exchange();

        assertThat(scrape).hasStatusOk();
        assertThat(new String(scrape.getResponse().getContentAsByteArray()))
                .contains("notification_sent_total", "notification_duplicate_total");
    }
}
