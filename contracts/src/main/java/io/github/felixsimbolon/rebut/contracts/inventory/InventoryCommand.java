package io.github.felixsimbolon.rebut.contracts.inventory;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.github.felixsimbolon.rebut.contracts.Message;
import java.util.UUID;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes(@JsonSubTypes.Type(value = InventoryCommand.HoldTickets.class, name = "HoldTickets"))
public sealed interface InventoryCommand extends Message {

    record HoldTickets(UUID messageId, UUID orderId, UUID categoryId, int quantity) implements InventoryCommand {
    }
}
