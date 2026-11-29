package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** With the gate on its counters are in the scrape; the default context, with it off, shows none. */
class StockGateMetricsTests extends StockGateTestBase {

    @Test
    void aGateOnScrapeShowsPassedTurnedAwaySkippedAndGivenBack() {
        setCounter(CATEGORY, 2);
        place("alice", "key-1", 2);
        post("bob", "key-1", 1);
        post("carol", "key-1", 1);

        String scrape = scrape();

        assertThat(scrape).contains("order_stockgate_passed_total");
        assertThat(scrape).contains("order_stockgate_turned_away_total");
        assertThat(scrape).contains("reason=\"redis_down\"");
        assertThat(scrape).contains("reason=\"no_counter\"");
        assertThat(scrape).contains("order_stockgate_given_back_total");
        assertThat(scrape).contains("change=\"raised\"");
        assertThat(scrape).contains("change=\"lowered\"");
        assertThat(scrape).contains("change=\"filled\"");
    }

    private String scrape() {
        byte[] body = mvc.get().uri("/actuator/prometheus").exchange().getResponse().getContentAsByteArray();
        return new String(body, StandardCharsets.UTF_8);
    }
}
