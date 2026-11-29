package io.github.felixsimbolon.rebut.order.stock;

import java.util.OptionalLong;

/**
 * What to do with one category's counter, given what Inventory says is available and how many tickets
 * Order's PENDING orders have taken from the counter that Inventory has not counted yet.
 */
record Reconciliation(Kind kind, long target, long delta) {

    enum Kind {
        /** No counter: set it to the target. */
        FILL,
        /** The counter is low, which sells too few tickets. Always corrected. */
        RAISE,
        /** The counter is high. Corrected only when no PENDING order could explain it. */
        LOWER,
        NONE
    }

    static Reconciliation decide(OptionalLong counter, long inventoryAvailable, long pendingTaken) {
        long target = Math.max(0, inventoryAvailable - pendingTaken);
        if (counter.isEmpty()) {
            return new Reconciliation(Kind.FILL, target, target);
        }
        long current = counter.getAsLong();
        if (current < target) {
            return new Reconciliation(Kind.RAISE, target, target - current);
        }
        if (current > target && pendingTaken == 0) {
            return new Reconciliation(Kind.LOWER, target, target - current);
        }
        return new Reconciliation(Kind.NONE, target, 0);
    }
}
