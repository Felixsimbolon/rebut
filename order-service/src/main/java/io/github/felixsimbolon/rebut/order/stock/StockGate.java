package io.github.felixsimbolon.rebut.order.stock;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * The door in front of the order row. It never decides that tickets exist, only that they are surely gone: Inventory's
 * conditional UPDATE still has the last word, so a counter that is too high costs a refused hold and never an oversale.
 * Redis trouble lets the buyer through, as the gateway's rate limiter does.
 */
@Component
public class StockGate {

    private static final Logger log = LoggerFactory.getLogger(StockGate.class);

    public enum Outcome {
        /** Pattern A, or the gate is off. */
        DISABLED,
        /** Redis did not answer, or the category has no counter yet. Nothing was taken. */
        SKIPPED,
        TURNED_AWAY,
        /** The counter let the order through and its tickets were taken from it. */
        PASSED,
        /** This Idempotency-Key took before. Nothing is taken now. */
        KNOWN;

        /**
         * Whether the order row about to be written owns tickets taken from the counter. For KNOWN that is the earlier
         * call's take, which has no row when that call failed before writing it.
         */
        public boolean tookStock() {
            return this == PASSED || this == KNOWN;
        }
    }

    private final StockGateProperties properties;
    private final StockStore store;
    private final StockGateMetrics metrics;
    private final FailureRun failures;
    private final AtomicLong nextWarnNanos = new AtomicLong(System.nanoTime());

    @Autowired
    StockGate(StockGateProperties properties, StockStore store, StockGateMetrics metrics) {
        this(properties, store, metrics,
                new FailureRun(properties.consecutiveFailuresToSkip(), properties.redisRetryInterval(), System::nanoTime));
    }

    StockGate(StockGateProperties properties, StockStore store, StockGateMetrics metrics, FailureRun failures) {
        this.properties = properties;
        this.store = store;
        this.metrics = metrics;
        this.failures = failures;
    }

    public boolean enabled() {
        return properties.enabled();
    }

    /** The first calls after startup would otherwise pay for the connection, class loading and loading the scripts. */
    @EventListener(ApplicationReadyEvent.class)
    void warmUp() {
        if (!properties.enabled()) {
            return;
        }
        Thread.ofVirtual().name("stock-gate-warm-up").start(() -> {
            try {
                store.counter(UUID.randomUUID());
            } catch (RuntimeException e) {
                log.debug("Stock gate warm-up did not reach Redis: {}", e.toString());
            }
        });
    }

    public Outcome admit(String buyerId, String idempotencyKey, UUID categoryId, int quantity) {
        if (!properties.enabled()) {
            return Outcome.DISABLED;
        }
        if (!failures.mayTry()) {
            metrics.skippedRedisDown();
            return Outcome.SKIPPED;
        }
        long startedNanos = failures.now();
        StockStore.Take take;
        try {
            take = store.take(buyerId, idempotencyKey, categoryId, quantity, properties.idempotencyMarkTtl());
        } catch (StockStoreUnavailable e) {
            failed(startedNanos, e);
            metrics.skippedRedisDown();
            return Outcome.SKIPPED;
        }
        failures.success();
        return switch (take) {
            case PASSED -> {
                metrics.passed();
                yield Outcome.PASSED;
            }
            case TURNED_AWAY -> {
                metrics.turnedAway();
                yield Outcome.TURNED_AWAY;
            }
            case NO_COUNTER -> {
                metrics.skippedNoCounter();
                yield Outcome.SKIPPED;
            }
            case KNOWN -> Outcome.KNOWN;
        };
    }

    /** Never throws: a give back that is lost leaves the counter low, and the reconciliation raises it. */
    public void giveBack(UUID categoryId, int quantity) {
        if (!properties.enabled()) {
            return;
        }
        if (!failures.mayTry()) {
            metrics.giveBackFailed();
            return;
        }
        long startedNanos = failures.now();
        try {
            boolean applied = store.giveBack(categoryId, quantity);
            failures.success();
            if (applied) {
                metrics.givenBack();
            } else {
                metrics.giveBackFailed();
            }
        } catch (StockStoreUnavailable e) {
            failed(startedNanos, e);
            metrics.giveBackFailed();
        }
    }

    private void failed(long startedNanos, StockStoreUnavailable e) {
        if (failures.failure(startedNanos)) {
            log.warn("Stock gate failed {} times in a row, not trying Redis for {}", properties.consecutiveFailuresToSkip(),
                    properties.redisRetryInterval());
        }
        long now = System.nanoTime();
        long next = nextWarnNanos.get();
        if (now - next >= 0 && nextWarnNanos.compareAndSet(next, now + properties.redisRetryInterval().toNanos())) {
            log.warn("Stock gate let a buyer through, Redis {}: {}", e.timeout() ? "timed out" : "failed", e.getCause().toString());
        }
    }
}
