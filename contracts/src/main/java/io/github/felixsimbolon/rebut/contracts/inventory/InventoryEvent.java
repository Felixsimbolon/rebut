package io.github.felixsimbolon.rebut.contracts.inventory;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.github.felixsimbolon.rebut.contracts.Message;
import java.time.Instant;
import java.util.UUID;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = InventoryEvent.TicketsHeld.class, name = "TicketsHeld"),
        @JsonSubTypes.Type(value = InventoryEvent.HoldRejected.class, name = "HoldRejected"),
        @JsonSubTypes.Type(value = InventoryEvent.HoldExpired.class, name = "HoldExpired"),
        @JsonSubTypes.Type(value = InventoryEvent.HoldConfirmed.class, name = "HoldConfirmed"),
        @JsonSubTypes.Type(value = InventoryEvent.ConfirmTooLate.class, name = "ConfirmTooLate")
})
public sealed interface InventoryEvent extends Message {

    /** amount is price times quantity, in whole rupiah. */
    record TicketsHeld(UUID messageId, UUID orderId, Instant expiresAt, long amount) implements InventoryEvent {
    }

    record HoldRejected(UUID messageId, UUID orderId, Reason reason) implements InventoryEvent {

        public enum Reason {
            SOLD_OUT,
            UNKNOWN_CATEGORY,
            INVALID_QUANTITY
        }
    }

    /** Nobody paid before the deadline and the tickets are back on sale. */
    record HoldExpired(UUID messageId, UUID orderId) implements InventoryEvent {
    }

    record HoldConfirmed(UUID messageId, UUID orderId) implements InventoryEvent {
    }

    /** The hold was released or expired before the confirm arrived, so the payment must be refunded. */
    record ConfirmTooLate(UUID messageId, UUID orderId) implements InventoryEvent {
    }
}
