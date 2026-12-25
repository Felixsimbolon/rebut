package io.github.felixsimbolon.rebut.contracts.inventory;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.github.felixsimbolon.rebut.contracts.Message;
import java.time.Instant;
import java.util.List;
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

    /**
     * amount is price times quantity, in whole rupiah. seats are the labels of a reserved category's seats.
     * eventId is the category's event, which the order's tickets are listed for resale under; an Inventory
     * from before resale leaves it out.
     */
    record TicketsHeld(UUID messageId, UUID orderId, Instant expiresAt, long amount,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> seats,
            @JsonInclude(JsonInclude.Include.NON_NULL) UUID eventId) implements InventoryEvent {

        public TicketsHeld {
            seats = seats == null ? List.of() : List.copyOf(seats);
        }

        public TicketsHeld(UUID messageId, UUID orderId, Instant expiresAt, long amount, List<String> seats) {
            this(messageId, orderId, expiresAt, amount, seats, null);
        }

        public TicketsHeld(UUID messageId, UUID orderId, Instant expiresAt, long amount) {
            this(messageId, orderId, expiresAt, amount, List.of(), null);
        }
    }

    record HoldRejected(UUID messageId, UUID orderId, Reason reason) implements InventoryEvent {

        public enum Reason {
            SOLD_OUT,
            UNKNOWN_CATEGORY,
            INVALID_QUANTITY,
            /** One of the named seats is held or sold. */
            SEATS_TAKEN,
            /** Enough seats are free, but no row has that many side by side. */
            NO_ADJACENT_SEATS,
            /** A seat id the category does not have, or seats named for a general category. */
            INVALID_SEATS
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
