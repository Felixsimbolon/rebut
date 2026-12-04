package io.github.felixsimbolon.rebut.payment.payment;

public enum PaymentStatus {
    /** We are about to call the bank, or are in the middle of it. */
    CHARGING,
    /** The circuit breaker refused the charge, so nothing reached the bank; a job tries again before the hold deadline. */
    CHARGE_DEFERRED,
    SUCCEEDED,
    /** No money moved. */
    FAILED,
    /** The bank did not answer; a background job keeps asking. */
    UNKNOWN,
    /** Money was charged and a refund is being asked for. */
    REFUND_PENDING,
    REFUNDED
}
