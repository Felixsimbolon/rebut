package io.github.felixsimbolon.rebut.messaging;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Reads the outbox backlog when Prometheus scrapes. The partial index on unpublished rows keeps both
 * queries cheap. A failed read reports NaN, so a database hiccup shows as a gap, not as a false zero.
 */
class OutboxMetrics implements MeterBinder {

    private final JdbcClient jdbc;

    OutboxMetrics(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder("outbox.unpublished", this, OutboxMetrics::unpublished)
                .description("Outbox rows not yet acknowledged by the broker")
                .register(registry);
        Gauge.builder("outbox.oldest.unpublished.age", this, OutboxMetrics::oldestAgeSeconds)
                .description("Age of the oldest unpublished outbox row, 0 when there is none")
                .baseUnit("seconds")
                .register(registry);
    }

    private double unpublished() {
        return read("SELECT count(*) FROM outbox WHERE published_at IS NULL");
    }

    private double oldestAgeSeconds() {
        // Ids grow with time, so the lowest unpublished id is the oldest row and the index finds it at once.
        return read("""
                SELECT coalesce(extract(epoch FROM now() - (
                    SELECT created_at FROM outbox WHERE published_at IS NULL ORDER BY id LIMIT 1)), 0)
                """);
    }

    private double read(String sql) {
        try {
            return jdbc.sql(sql).query(Double.class).single();
        } catch (RuntimeException e) {
            return Double.NaN;
        }
    }
}
