package io.github.felixsimbolon.rebut.order.stock;

import java.time.Duration;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;

/** Every Redis call of the gate and the reconciliation. Each one throws {@link StockStoreUnavailable} when Redis does not answer. */
interface StockStore {

    enum Take {
        /** This Idempotency-Key already took; nothing was taken now. */
        KNOWN,
        NO_COUNTER,
        TURNED_AWAY,
        PASSED
    }

    enum Adjust {
        APPLIED, MISSING, CHANGED
    }

    Take take(String buyerId, String idempotencyKey, UUID categoryId, int quantity, Duration markLifetime);

    /** False when the counter does not exist, in which case nothing was added. */
    boolean giveBack(UUID categoryId, int quantity);

    Set<UUID> categories();

    OptionalLong counter(UUID categoryId);

    /** False when a counter already exists. */
    boolean fill(UUID categoryId, long value);

    /** @param expected when set, the delta is applied only if the counter still holds this value */
    Adjust adjust(UUID categoryId, Long expected, long delta);

    void forget(UUID categoryId);

    /** True for the one caller that may reconcile in this interval, across all instances. */
    boolean claimReconcile(Duration interval);
}
