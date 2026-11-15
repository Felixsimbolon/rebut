package io.github.felixsimbolon.rebut.inventory.hold;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** The registry is shared by every test class, so each metric is compared with its value before the test. */
class MetricsTests extends HoldTestBase {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    MeterRegistry registry;

    @Autowired
    HoldSweeper sweeper;

    @Test
    void scrapeShowsHoldsExpiriesSweeperRunsAndOutbox() {
        double held = counter("inventory.holds", "outcome", "held");
        double rejected = counter("inventory.holds", "outcome", "rejected");
        double repeated = counter("inventory.holds", "outcome", "repeat");
        double expired = counter("inventory.holds.expired");
        double published = counter("outbox.published");
        long runs = registry.timer("inventory.sweeper.run").count();

        UUID category = category(1);
        UUID first = UUID.randomUUID();
        holds.hold(first, category, 1);
        holds.hold(first, category, 1);
        holds.hold(UUID.randomUUID(), category, 1);
        clock.advance(Duration.ofMinutes(10));
        sweeper.sweepAll();
        mvc.get().uri("/events/" + UUID.randomUUID() + "/categories").exchange();
        // The sweeper put a HoldExpired on the outbox; the publisher marks it sent in the background.
        await().atMost(Duration.ofSeconds(30)).until(() -> counter("outbox.published") >= published + 1);

        String scrape = scrape();

        assertThat(sample(scrape, "inventory_holds_total", "outcome=\"held\"")).isEqualTo(held + 1);
        assertThat(sample(scrape, "inventory_holds_total", "outcome=\"rejected\"")).isEqualTo(rejected + 1);
        assertThat(sample(scrape, "inventory_holds_total", "outcome=\"repeat\"")).isEqualTo(repeated + 1);
        assertThat(sample(scrape, "inventory_holds_expired_total", "")).isEqualTo(expired + 1);
        assertThat(sample(scrape, "inventory_sweeper_run_seconds_count", "")).isEqualTo(runs + 1);
        assertThat(sample(scrape, "outbox_published_total", "")).isGreaterThanOrEqualTo(published + 1);
        assertThat(sample(scrape, "outbox_unpublished", "")).isGreaterThanOrEqualTo(0);
        assertThat(sample(scrape, "outbox_oldest_unpublished_age_seconds", "")).isGreaterThanOrEqualTo(0);
        assertThat(scrape).contains("inbox_duplicates_total");
        assertThat(scrape).contains("http_server_requests_seconds_bucket");
        assertThat(scrape).contains("application=\"inventory-service\"");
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
