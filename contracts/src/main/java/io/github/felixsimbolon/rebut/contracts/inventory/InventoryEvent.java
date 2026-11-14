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
        @JsonSubTypes.Type(value = InventoryEvent.HoldExpired.class, name = "HoldExpired")
})
public sealed interface InventoryEvent extends Message {

    record TicketsHeld(UUID messageId, UUID orderId, Instant expiresAt) implements InventoryEvent {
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
}
