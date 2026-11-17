package io.github.felixsimbolon.rebut.contracts.notification;

import io.github.felixsimbolon.rebut.contracts.Message;
import java.time.Instant;
import java.util.UUID;

/** Order to Notification: tell the buyer how the order ended. Travels on RabbitMQ, not Kafka. */
public record NotificationJob(UUID messageId, UUID orderId, String buyerId, Kind kind, Instant occurredAt)
        implements Message {

    /** One kind per final outcome the buyer is told about. */
    public enum Kind {
        CONFIRMED,
        PAYMENT_FAILED,
        REFUNDED,
        EXPIRED
    }
}
