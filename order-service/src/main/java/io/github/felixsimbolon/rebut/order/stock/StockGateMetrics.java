package io.github.felixsimbolon.rebut.order.stock;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Registered only when the gate is on, so the metrics being present tells a reader, and the demo, that Pattern B is
 * running. With it off these methods do nothing.
 */
@Component
class StockGateMetrics {

    private final boolean registered;
    private Counter passed;
    private Counter turnedAway;
    private Counter skippedRedisDown;
    private Counter skippedNoCounter;
    private Counter givenBack;
    private Counter giveBackFailed;
    private Counter raised;
    private Counter lowered;
    private Counter filled;
    private Counter skippedInventoryDown;
    private Counter skippedRedisDownTick;
    private Counter skippedCounterMoved;
    private Counter reconcileRuns;

    StockGateMetrics(StockGateProperties properties, MeterRegistry registry) {
        registered = properties.enabled();
        if (!registered) {
            return;
        }
        passed = Counter.builder("order.stockgate.passed")
                .description("Orders the counter let through after taking their tickets from it").register(registry);
        turnedAway = Counter.builder("order.stockgate.turned_away")
                .description("Orders answered 409 SOLD_OUT because the counter was too low; no order row was written")
                .register(registry);
        skippedRedisDown = skipped(registry, "redis_down");
        skippedNoCounter = skipped(registry, "no_counter");
        givenBack = Counter.builder("order.stockgate.given_back")
                .description("Orders whose tickets were added back to the counter after SOLD_OUT, FAILED, EXPIRED, PAYMENT_FAILED or CANCELLED")
                .register(registry);
        giveBackFailed = Counter.builder("order.stockgate.give_back_failed")
                .description("Give backs that did not reach a counter (Redis not answering, or no counter); reconciliation corrects it")
                .register(registry);
        raised = reconciled(registry, "raised");
        lowered = reconciled(registry, "lowered");
        filled = reconciled(registry, "filled");
        skippedInventoryDown = reconcileSkipped(registry, "inventory_down");
        skippedRedisDownTick = reconcileSkipped(registry, "redis_down");
        skippedCounterMoved = reconcileSkipped(registry, "counter_moved");
        reconcileRuns = Counter.builder("order.stockgate.reconcile_runs")
                .description("Intervals in which this instance won the claim and reconciled; one instance per interval does")
                .register(registry);
    }

    void passed() {
        if (registered) {
            passed.increment();
        }
    }

    void turnedAway() {
        if (registered) {
            turnedAway.increment();
        }
    }

    void skippedRedisDown() {
        if (registered) {
            skippedRedisDown.increment();
        }
    }

    void skippedNoCounter() {
        if (registered) {
            skippedNoCounter.increment();
        }
    }

    void givenBack() {
        if (registered) {
            givenBack.increment();
        }
    }

    void giveBackFailed() {
        if (registered) {
            giveBackFailed.increment();
        }
    }

    void raised() {
        if (registered) {
            raised.increment();
        }
    }

    void lowered() {
        if (registered) {
            lowered.increment();
        }
    }

    void filled() {
        if (registered) {
            filled.increment();
        }
    }

    void reconcileRan() {
        if (registered) {
            reconcileRuns.increment();
        }
    }

    void reconcileSkippedInventoryDown() {
        if (registered) {
            skippedInventoryDown.increment();
        }
    }

    void reconcileSkippedRedisDown() {
        if (registered) {
            skippedRedisDownTick.increment();
        }
    }

    void reconcileSkippedCounterMoved() {
        if (registered) {
            skippedCounterMoved.increment();
        }
    }

    private static Counter skipped(MeterRegistry registry, String reason) {
        return Counter.builder("order.stockgate.skipped")
                .description("Orders let through without the counter, because Redis did not answer or the category has no counter yet")
                .tag("reason", reason).register(registry);
    }

    private static Counter reconciled(MeterRegistry registry, String change) {
        return Counter.builder("order.stockgate.reconciled")
                .description("Counters changed to match Inventory, one per category per change")
                .tag("change", change).register(registry);
    }

    private static Counter reconcileSkipped(MeterRegistry registry, String reason) {
        return Counter.builder("order.stockgate.reconcile_skipped")
                .description("Reconciliation work left for a later tick")
                .tag("reason", reason).register(registry);
    }
}
