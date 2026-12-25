package io.github.felixsimbolon.rebut.order.stock;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.order.stock.InventoryStock.InventoryUnavailable;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StockReconcilerUnitTests {

    private static final UUID CATEGORY = UUID.fromString("00000000-0000-7000-8000-000000000001");
    private static final UUID OTHER = UUID.fromString("00000000-0000-7000-8000-000000000002");

    private final FakeStockStore store = new FakeStockStore();
    private final Map<UUID, Long> available = new HashMap<>();
    private final Map<UUID, Long> pending = new HashMap<>();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private boolean inventoryDown;

    private final InventoryStock inventory = category -> {
        if (inventoryDown) {
            throw new InventoryUnavailable("Inventory is down", new IllegalStateException());
        }
        Long value = available.get(category);
        return value == null ? OptionalLong.empty() : OptionalLong.of(value);
    };

    private StockReconciler reconciler() {
        StockGateProperties properties = new StockGateProperties(true, Duration.ofMinutes(10), Duration.ofMillis(500), 3,
                Duration.ofSeconds(2), Duration.ofSeconds(5), "http://inventory", Duration.ofSeconds(2));
        return new StockReconciler(store, inventory, category -> pending.getOrDefault(category, 0L), properties,
                new StockGateMetrics(properties, registry));
    }

    private double count(String name, String tagKey, String tagValue) {
        var counter = registry.find(name).tag(tagKey, tagValue).counter();
        return counter == null ? -1 : counter.count();
    }

    private void tracked(UUID category, Long counter, long inventoryAvailable) {
        store.categories.add(category);
        if (counter != null) {
            store.counters.put(category, counter);
        }
        available.put(category, inventoryAvailable);
    }

    @Test
    void raisesALowCounterToInventoryMinusPendingOrders() {
        tracked(CATEGORY, 2L, 10);
        pending.put(CATEGORY, 3L);

        reconciler().tick();

        assertThat(store.counters.get(CATEGORY)).isEqualTo(7);
        assertThat(count("order.stockgate.reconciled", "change", "raised")).isEqualTo(1);
    }

    @Test
    void lowersAHighCounterWhenNoOrderIsPending() {
        tracked(CATEGORY, 10L, 6);

        reconciler().tick();

        assertThat(store.counters.get(CATEGORY)).isEqualTo(6);
        assertThat(count("order.stockgate.reconciled", "change", "lowered")).isEqualTo(1);
    }

    @Test
    void doesNotLowerWhileAnOrderIsPending() {
        tracked(CATEGORY, 10L, 6);
        pending.put(CATEGORY, 2L);

        reconciler().tick();

        assertThat(store.counters.get(CATEGORY)).isEqualTo(10);
        assertThat(count("order.stockgate.reconciled", "change", "lowered")).isZero();
    }

    /** Inventory's total was cut from 10 to 4 while an order was PENDING: the counter converges when that order settles. */
    @Test
    void aCounterLeftHighByASmallerTotalConvergesOnceThePendingOrderSettles() {
        tracked(CATEGORY, 10L, 4);
        pending.put(CATEGORY, 1L);

        reconciler().tick();
        assertThat(store.counters.get(CATEGORY)).isEqualTo(10);

        pending.put(CATEGORY, 0L);
        reconciler().tick();
        assertThat(store.counters.get(CATEGORY)).isEqualTo(4);
    }

    /** Inventory's total was raised from 4 to 10: the counter is raised at once, pending orders or not. */
    @Test
    void aCounterLeftLowByABiggerTotalIsRaisedAtOnce() {
        tracked(CATEGORY, 4L, 10);
        pending.put(CATEGORY, 1L);

        reconciler().tick();

        assertThat(store.counters.get(CATEGORY)).isEqualTo(9);
    }

    @Test
    void fillsAMissingCounter() {
        tracked(CATEGORY, null, 8);
        pending.put(CATEGORY, 1L);

        reconciler().tick();

        assertThat(store.counters.get(CATEGORY)).isEqualTo(7);
        assertThat(count("order.stockgate.reconciled", "change", "filled")).isEqualTo(1);
    }

    @Test
    void aTakeLandingBetweenTheReadAndARaiseIsKept() {
        tracked(CATEGORY, 2L, 10);
        store.afterCounterRead = () -> store.counters.merge(CATEGORY, -1L, Long::sum);

        reconciler().tick();

        // Target 10 less the one ticket a buyer took meanwhile; a write of 10 would have lost it.
        assertThat(store.counters.get(CATEGORY)).isEqualTo(9);
    }

    @Test
    void aTakeLandingBetweenTheReadAndALowerStopsTheLowering() {
        tracked(CATEGORY, 10L, 6);
        store.afterCounterRead = () -> store.counters.merge(CATEGORY, -1L, Long::sum);

        reconciler().tick();

        assertThat(store.counters.get(CATEGORY)).isEqualTo(9);
        assertThat(count("order.stockgate.reconcile_skipped", "reason", "counter_moved")).isEqualTo(1);
    }

    @Test
    void aCategoryInventoryDoesNotKnowIsForgotten() {
        store.categories.add(CATEGORY);
        store.counters.put(CATEGORY, 4L);

        reconciler().tick();

        assertThat(store.categories).isEmpty();
        assertThat(store.counters).isEmpty();
    }

    @Test
    void inventoryDownSkipsTheWholeTick() {
        tracked(CATEGORY, 2L, 10);
        tracked(OTHER, 2L, 10);
        inventoryDown = true;

        reconciler().tick();

        assertThat(store.counters.get(CATEGORY)).isEqualTo(2);
        assertThat(store.counters.get(OTHER)).isEqualTo(2);
        assertThat(count("order.stockgate.reconcile_skipped", "reason", "inventory_down")).isEqualTo(1);
    }

    @Test
    void redisDownSkipsTheTickWithoutThrowing() {
        tracked(CATEGORY, 2L, 10);
        store.down = true;

        reconciler().tick();

        assertThat(count("order.stockgate.reconcile_skipped", "reason", "redis_down")).isEqualTo(1);
    }

    @Test
    void doesNothingWhenAnotherInstanceHoldsTheTick() {
        tracked(CATEGORY, 2L, 10);
        store.lockHeldByAnother = true;

        reconciler().tick();

        assertThat(store.counters.get(CATEGORY)).isEqualTo(2);
        assertThat(registry.get("order.stockgate.reconcile_runs").counter().count()).isZero();
    }

    /** What the scale tests add up across instances: one for each interval in which this instance acted. */
    @Test
    void countsTheTicksInWhichItActed() {
        StockReconciler reconciler = reconciler();

        reconciler.tick();
        store.lockHeldByAnother = true;
        reconciler.tick();

        assertThat(registry.get("order.stockgate.reconcile_runs").counter().count()).isEqualTo(1);
    }

    @Test
    void aCounterAlreadyRightIsLeftAlone() {
        tracked(CATEGORY, 7L, 10);
        pending.put(CATEGORY, 3L);

        reconciler().tick();

        assertThat(store.counters.get(CATEGORY)).isEqualTo(7);
    }
}
