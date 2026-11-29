package io.github.felixsimbolon.rebut.order.orders;

public enum OrderStatus {
    PENDING,
    HELD,
    SOLD_OUT,
    /** Inventory refused the request, for example an unknown category. */
    FAILED,
    /** The hold ran out. If a payment still succeeds afterwards, the order moves on to a refund. */
    EXPIRED,
    PAYING,
    /** The bank did not answer; Payment keeps asking it. */
    PAYMENT_CHECKING,
    /** The bank took the money; Inventory is asked to confirm the tickets. */
    CONFIRMING,
    CONFIRMED,
    /** Declined or bank unavailable. No money moved and the tickets were released. */
    PAYMENT_FAILED,
    REFUND_PENDING,
    REFUNDED,
    /** The buyer gave up a held order before paying. Final: the hold is released and nothing was charged. */
    CANCELLED
}
