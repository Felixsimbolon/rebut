package io.github.felixsimbolon.rebut.payment.payment;

public enum JobResult {
    /** Handled, or nothing left to do. The message can be acknowledged. */
    DONE,
    /** Out of time. The message goes to the dead letter queue for a person to handle. */
    GAVE_UP
}
