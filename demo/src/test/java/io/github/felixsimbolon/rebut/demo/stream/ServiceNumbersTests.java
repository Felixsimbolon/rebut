package io.github.felixsimbolon.rebut.demo.stream;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.demo.Prometheus;
import io.github.felixsimbolon.rebut.demo.stream.SnapshotHub.Metric;
import java.util.List;
import org.junit.jupiter.api.Test;

class ServiceNumbersTests {

    private static final List<Metric> METRICS = List.of(
            new Metric("orders confirmed", "order_transitions_total", "to=\"CONFIRMED\""),
            new Metric("turned away at the door", "order_stockgate_turned_away_total", true));

    @Test
    void theGateNumberIsLeftOutWhenTheServiceHasNoSuchMetric() {
        Prometheus page = Prometheus.parse("order_transitions_total{to=\"CONFIRMED\"} 5.0\n");

        assertThat(SnapshotHub.numbersOf(METRICS, page)).containsOnlyKeys("orders confirmed");
    }

    @Test
    void theGateNumberIsShownEvenAtZeroOnceTheMetricExists() {
        Prometheus page = Prometheus.parse("""
                order_transitions_total{to="CONFIRMED"} 5.0
                order_stockgate_turned_away_total{application="order-service"} 0.0
                """);

        assertThat(SnapshotHub.numbersOf(METRICS, page))
                .containsEntry("orders confirmed", 5L)
                .containsEntry("turned away at the door", 0L);
    }

    @Test
    void theGateNumberCountsTurnedAwayOrders() {
        Prometheus page = Prometheus.parse("order_stockgate_turned_away_total 41.0\n");

        assertThat(SnapshotHub.numbersOf(METRICS, page)).containsEntry("turned away at the door", 41L);
    }
}
