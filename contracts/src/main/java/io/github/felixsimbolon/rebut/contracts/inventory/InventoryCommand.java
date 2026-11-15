package io.github.felixsimbolon.rebut.contracts.inventory;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.github.felixsimbolon.rebut.contracts.Message;
import java.util.UUID;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = InventoryCommand.HoldTickets.class, name = "HoldTickets"),
        @JsonSubTypes.Type(value = InventoryCommand.ConfirmHold.class, name = "ConfirmHold"),
        @JsonSubTypes.Type(value = InventoryCommand.ReleaseHold.class, name = "ReleaseHold")
})
public sealed interface InventoryCommand extends Message {

    record HoldTickets(UUID messageId, UUID orderId, UUID categoryId, int quantity) implements InventoryCommand {
    }

    /** The order is paid. Answered with HoldConfirmed, or ConfirmTooLate if the hold was already given back. */
    record ConfirmHold(UUID messageId, UUID orderId) implements InventoryCommand {
    }

    /** The payment failed. Not answered: the order is already settled on Order's side. */
    record ReleaseHold(UUID messageId, UUID orderId) implements InventoryCommand {
    }
}
