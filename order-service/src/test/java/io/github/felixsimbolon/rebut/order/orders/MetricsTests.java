package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

/** The registry is shared by every test class, so each metric is compared with its value before the test. */
class MetricsTests extends KafkaTestBase {

    @Autowired
    MeterRegistry registry;

    @Test
    void scrapeShowsTransitionsDuplicatesAndOutbox() {
        double pending = transitions("PENDING");
        double held = transitions("HELD");
        double paying = transitions("PAYING");
        double confirming = transitions("CONFIRMING");
        double duplicates = counter("inbox.duplicates");
        double published = counter("outbox.published");

        UUID order = place("alice", "key-" + UUID.randomUUID(), 2);
        publish(new TicketsHeld(UUID.randomUUID(), order, Instant.now().plus(10, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MICROS), 300_000L));
        awaitStatus(order, OrderStatus.HELD);
        mvc.post().uri("/orders/" + order + "/pay")
                .header("X-Buyer-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentMethod\":\"tok_ok\"}")
                .exchange();
        PaymentSucceeded succeeded = new PaymentSucceeded(UUID.randomUUID(), order);
        publish(succeeded);
        publish(succeeded);
        awaitStatus(order, OrderStatus.CONFIRMING);
        await().atMost(Duration.ofSeconds(30)).until(() -> counter("inbox.duplicates") >= duplicates + 1);
        await().atMost(Duration.ofSeconds(30)).until(() -> counter("outbox.published") >= published + 3);

        String scrape = scrape();

        assertThat(sample(scrape, "order_transitions_total", "to=\"PENDING\"")).isEqualTo(pending + 1);
        assertThat(sample(scrape, "order_transitions_total", "to=\"HELD\"")).isEqualTo(held + 1);
        assertThat(sample(scrape, "order_transitions_total", "to=\"PAYING\"")).isEqualTo(paying + 1);
        assertThat(sample(scrape, "order_transitions_total", "to=\"CONFIRMING\"")).isEqualTo(confirming + 1);
        assertThat(sample(scrape, "inbox_duplicates_total", "")).isEqualTo(duplicates + 1);
        assertThat(sample(scrape, "outbox_published_total", "")).isGreaterThanOrEqualTo(published + 3);
        assertThat(sample(scrape, "outbox_unpublished", "")).isGreaterThanOrEqualTo(0);
        assertThat(sample(scrape, "outbox_oldest_unpublished_age_seconds", "")).isGreaterThanOrEqualTo(0);
        assertThat(scrape).contains("http_server_requests_seconds_bucket");
        assertThat(scrape).contains("application=\"order-service\"");
    }

    @Test
    void withTheStockGateOffTheScrapeHasNoStockGateMetrics() {
        assertThat(scrape()).doesNotContain("order_stockgate");
    }

    private double transitions(String to) {
        return counter("order.transitions", "to", to);
    }

    private double counter(String name, String... tags) {
        var counter = registry.find(name).tags(tags).counter();
        return counter == null ? 0 : counter.count();
    }

    private String scrape() {
        byte[] body = mvc.get().uri("/actuator/prometheus").exchange().getResponse().getContentAsByteArray();
        return new String(body, StandardCharsets.UTF_8);
    }

    /** Value of the first sample of the metric whose labels contain the given text. */
    private static double sample(String scrape, String metric, String labelText) {
        Matcher matcher = Pattern.compile("^" + Pattern.quote(metric) + "(\\{[^}]*\\})? (\\S+)$", Pattern.MULTILINE)
                .matcher(scrape);
        while (matcher.find()) {
            String labels = matcher.group(1) == null ? "" : matcher.group(1);
            if (labels.contains(labelText)) {
                return Double.parseDouble(matcher.group(2));
            }
        }
        throw new AssertionError("No sample of " + metric + " with " + labelText + " in the scrape");
    }
}
