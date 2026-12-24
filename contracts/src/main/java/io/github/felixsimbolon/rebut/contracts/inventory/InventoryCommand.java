package io.github.felixsimbolon.rebut.contracts.inventory;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.github.felixsimbolon.rebut.contracts.Message;
import java.util.List;
import java.util.UUID;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = InventoryCommand.HoldTickets.class, name = "HoldTickets"),
        @JsonSubTypes.Type(value = InventoryCommand.ConfirmHold.class, name = "ConfirmHold"),
        @JsonSubTypes.Type(value = InventoryCommand.ReleaseHold.class, name = "ReleaseHold")
})
public sealed interface InventoryCommand extends Message {

    /**
     * For a reserved category, seatIds names the exact seats and quantity is their number. Without seatIds Inventory
     * picks quantity seats itself, side by side in one row unless together is false. Both are left out for a general
     * category.
     */
    record HoldTickets(UUID messageId, UUID orderId, UUID categoryId, int quantity,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<UUID> seatIds,
            @JsonInclude(JsonInclude.Include.NON_NULL) Boolean together) implements InventoryCommand {

        public HoldTickets {
            seatIds = seatIds == null ? List.of() : List.copyOf(seatIds);
        }

        public HoldTickets(UUID messageId, UUID orderId, UUID categoryId, int quantity) {
            this(messageId, orderId, categoryId, quantity, List.of(), null);
        }
    }

    /** The order is paid. Answered with HoldConfirmed, or ConfirmTooLate if the hold was already given back. */
    record ConfirmHold(UUID messageId, UUID orderId) implements InventoryCommand {
    }

    /** The payment failed. Not answered: the order is already settled on Order's side. */
    record ReleaseHold(UUID messageId, UUID orderId) implements InventoryCommand {
    }
}
