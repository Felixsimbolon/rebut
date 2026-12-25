package io.github.felixsimbolon.rebut.order.stock;

import io.github.felixsimbolon.rebut.order.orders.Orders;
import io.github.felixsimbolon.rebut.order.stock.InventoryStock.InventoryUnavailable;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToLongFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Brings each counter back to what Inventory says, minus the tickets of orders Inventory has not seen yet. Runs in
 * every Order instance but Redis lets one act per interval. It also fills a counter that is missing, and drops the
 * counter of a category that should have none (unknown to Inventory, or reserved seating).
 */
@Component
@ConditionalOnBooleanProperty("order.stock-gate.enabled")
class StockReconciler {

    private static final Logger log = LoggerFactory.getLogger(StockReconciler.class);

    private final StockStore store;
    private final InventoryStock inventory;
    private final ToLongFunction<UUID> pendingTaken;
    private final StockGateProperties properties;
    private final StockGateMetrics metrics;

    @Autowired
    StockReconciler(StockStore store, InventoryStock inventory, Orders orders, StockGateProperties properties,
            StockGateMetrics metrics) {
        this(store, inventory, orders::pendingStockTaken, properties, metrics);
    }

    StockReconciler(StockStore store, InventoryStock inventory, ToLongFunction<UUID> pendingTaken,
            StockGateProperties properties, StockGateMetrics metrics) {
        this.store = store;
        this.inventory = inventory;
        this.pendingTaken = pendingTaken;
        this.properties = properties;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${order.stock-gate.reconcile-interval:5s}")
    void tick() {
        try {
            if (!store.claimReconcile(properties.reconcileInterval())) {
                return;
            }
            metrics.reconcileRan();
            Set<UUID> categories = store.categories();
            for (UUID category : categories) {
                reconcile(category);
            }
        } catch (StockStoreUnavailable e) {
            metrics.reconcileSkippedRedisDown();
            log.warn("Stock reconciliation skipped, Redis did not answer: {}", e.getCause().toString());
        } catch (InventoryUnavailable e) {
            metrics.reconcileSkippedInventoryDown();
            log.warn("Stock reconciliation skipped, {}", e.getMessage());
        }
    }

    /** The counter is read first and the pending orders last, so a take that lands in between can only leave the target too high. */
    private void reconcile(UUID category) throws InventoryUnavailable {
        OptionalLong counter = store.counter(category);
        OptionalLong available = inventory.available(category);
        if (available.isEmpty()) {
            store.forget(category);
            return;
        }
        Reconciliation decision = Reconciliation.decide(counter, available.getAsLong(), pendingTaken.applyAsLong(category));
        switch (decision.kind()) {
            case FILL -> {
                if (store.fill(category, decision.target())) {
                    metrics.filled();
                }
            }
            case RAISE -> {
                if (store.adjust(category, null, decision.delta()) == StockStore.Adjust.APPLIED) {
                    metrics.raised();
                }
            }
            case LOWER -> {
                switch (store.adjust(category, counter.getAsLong(), decision.delta())) {
                    case APPLIED -> metrics.lowered();
                    case CHANGED -> metrics.reconcileSkippedCounterMoved();
                    case MISSING -> { }
                }
            }
            case NONE -> { }
        }
    }
}
