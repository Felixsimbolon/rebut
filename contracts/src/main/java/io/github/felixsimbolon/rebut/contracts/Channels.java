package io.github.felixsimbolon.rebut.contracts;

/** Redis pub/sub channels shared between services. A message on one is a hint that may be lost, never a record. */
public final class Channels {

    /** Order to the gateways: an order changed status, as {@link io.github.felixsimbolon.rebut.contracts.order.OrderStatusChanged}. */
    public static final String ORDER_STATUS = "order:status";

    private Channels() {
    }
}
