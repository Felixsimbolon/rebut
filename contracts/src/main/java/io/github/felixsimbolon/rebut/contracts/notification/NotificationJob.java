package io.github.felixsimbolon.rebut.contracts.notification;

import io.github.felixsimbolon.rebut.contracts.Message;
import java.time.Instant;
import java.util.UUID;

/**
 * Order to Notification: tell the buyer how the order ended. Travels on RabbitMQ, not Kafka.
 *
 * {@code email} is null for simulated buyers and bots, so no mail is sent for them. {@code categoryId} and
 * {@code quantity} are only read to write a mail; a job from before they existed has them null.
 */
public record NotificationJob(UUID messageId, UUID orderId, String buyerId, Kind kind, Instant occurredAt,
        UUID categoryId, Integer quantity, String email) implements Message {

    /** One kind per final outcome the buyer is told about. */
    public enum Kind {
        CONFIRMED,
        PAYMENT_FAILED,
        REFUNDED,
        EXPIRED
    }
}
