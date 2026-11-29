package io.github.felixsimbolon.rebut.demo.rush;

import java.util.Set;
import java.util.UUID;

/** One order of the rush as the driver last saw it. */
public final class OrderRecord {

    /** Statuses after which an order does not move again, except EXPIRED when the payment succeeded late. */
    public static final Set<String> FINAL = Set.of("CONFIRMED", "PAYMENT_FAILED", "REFUNDED", "EXPIRED", "SOLD_OUT", "FAILED", "CANCELLED");

    /** Final statuses after which an order is really done: an EXPIRED order may still be charged and refunded later. */
    public static final Set<String> SETTLED = Set.of("CONFIRMED", "PAYMENT_FAILED", "REFUNDED", "SOLD_OUT", "FAILED", "CANCELLED");

    public final UUID id;
    public final String buyerId;
    public final int quantity;
    /** True for an order placed through the Buy it yourself panel, which the simulated buyers' numbers leave out. */
    public final boolean visitor;
    private volatile String status = "PENDING";
    private volatile long finalAtNanos;
    private volatile boolean buyerDone;

    public OrderRecord(UUID id, String buyerId, int quantity) {
        this(id, buyerId, quantity, false);
    }

    public OrderRecord(UUID id, String buyerId, int quantity, boolean visitor) {
        this.id = id;
        this.buyerId = buyerId;
        this.quantity = quantity;
        this.visitor = visitor;
    }

    public String status() {
        return status;
    }

    /** {@link System#nanoTime()} of the first look that showed a final status, 0 while the order is in flight. */
    public long finalAtNanos() {
        return finalAtNanos;
    }

    public synchronized void update(String newStatus) {
        String previous = status;
        status = newStatus;
        if (!FINAL.contains(newStatus)) {
            finalAtNanos = 0;
        } else if (finalAtNanos == 0 || !newStatus.equals(previous)) {
            // EXPIRED can become REFUNDED between two looks; the time must restart or a charge read in that gap reads as a breach.
            finalAtNanos = System.nanoTime();
        }
    }

    public boolean buyerDone() {
        return buyerDone;
    }

    public void buyerDone(boolean done) {
        buyerDone = done;
    }
}
