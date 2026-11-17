package io.github.felixsimbolon.rebut.contracts;

/** RabbitMQ queues shared between services. Kafka topics are in {@link Topics}. */
public final class Queues {

    /** Order to Notification: one job per order outcome the buyer is told about. */
    public static final String NOTIFICATION_JOBS = "notification.jobs";

    /** Where a notification job lands after its retries are used up. */
    public static final String NOTIFICATION_JOBS_DLQ = NOTIFICATION_JOBS + ".dlq";

    private Queues() {
    }
}
