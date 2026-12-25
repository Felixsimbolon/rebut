package io.github.felixsimbolon.rebut.order.resale;

/** The saga of one resale purchase. COMPLETED, PAYMENT_FAILED and REFUNDED are final. */
public enum ResaleStatus {
    /** The listing is held for this buyer until reservedUntil. */
    RESERVED,
    PAYING,
    /** The bank has not answered; Payment keeps asking it. */
    PAYMENT_CHECKING,
    /** The money is in and the ticket is moving. Committed together with PAYOUT_PENDING, so nobody sees it. */
    TRANSFERRING,
    /** The buyer has the ticket and the seller is owed the money. */
    PAYOUT_PENDING,
    COMPLETED,
    PAYMENT_FAILED,
    /** The reservation ran out. A payment still in flight can bring it back to TRANSFERRING or a refund. */
    EXPIRED,
    REFUND_PENDING,
    REFUNDED
}
