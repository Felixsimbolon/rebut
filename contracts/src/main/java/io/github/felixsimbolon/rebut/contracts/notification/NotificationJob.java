package io.github.felixsimbolon.rebut.contracts.notification;

import io.github.felixsimbolon.rebut.contracts.Message;
import java.time.Instant;
import java.util.UUID;

/**
 * Order to Notification: tell the buyer how an order, a transfer or a resale ended. Travels on RabbitMQ, not Kafka.
 * {@code orderId} is the order, or for the resale kinds the resale purchase, or for TRANSFER_RECEIVED the
 * ticket_transfer row; one notification is sent per orderId and kind.
 *
 * {@code email} is null for simulated buyers and bots, so no mail is sent for them. {@code categoryId} and
 * {@code quantity} are only read to write a mail; a job from before they existed has them null.
 */
public record NotificationJob(UUID messageId, UUID orderId, String buyerId, Kind kind, Instant occurredAt,
        UUID categoryId, Integer quantity, String email) implements Message {

    /** One kind per outcome someone is told about. */
    public enum Kind {
        CONFIRMED,
        PAYMENT_FAILED,
        REFUNDED,
        EXPIRED,
        /** To the new owner, after claiming a transferred ticket. */
        TRANSFER_RECEIVED,
        /** To the buyer of a resale ticket, once it is theirs. */
        RESALE_BOUGHT,
        /** To the seller, once the bank has paid them. */
        RESALE_SOLD
    }
}
