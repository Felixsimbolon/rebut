package io.github.felixsimbolon.rebut.payment.jobs;

/** The kinds of background job. Each has a work queue, wait queues that delay it, and a dead letter queue. */
public enum JobKind {

    /** Try again a charge that the circuit breaker refused before anything was sent. */
    CHARGE(Queues.CHARGE),
    /** Ask the bank what became of a charge we did not get an answer for. */
    RECHECK(Queues.RECHECK),
    /** Ask the bank to give the money back. */
    REFUND(Queues.REFUND),
    /** Ask the bank to pay the seller of a resold ticket. The job's id is the resale purchase's. */
    PAYOUT(Queues.PAYOUT);

    /** Queue names as constants, because a listener annotation needs compile-time strings. */
    public static final class Queues {

        public static final String CHARGE = "payment.charge";
        public static final String RECHECK = "payment.recheck";
        public static final String REFUND = "payment.refund";
        public static final String PAYOUT = "payment.payout";

        private Queues() {
        }
    }

    private final String queue;

    JobKind(String queue) {
        this.queue = queue;
    }

    public String queue() {
        return queue;
    }

    public String deadLetterQueue() {
        return queue + ".dlq";
    }

    String waitQueue(String delayLabel) {
        return queue + ".wait." + delayLabel;
    }
}
