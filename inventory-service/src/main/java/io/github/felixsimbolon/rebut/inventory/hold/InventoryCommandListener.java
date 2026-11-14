package io.github.felixsimbolon.rebut.inventory.hold;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.HoldTickets;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected.Reason;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository;
import io.github.felixsimbolon.rebut.messaging.Inbox;
import io.github.felixsimbolon.rebut.messaging.Outbox;
import java.util.UUID;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The inbox entry, the hold and the reply are saved in one transaction. A crash before the commit
 * leaves no trace and Kafka delivers the command again; after the commit the inbox skips it.
 */
@Component
class InventoryCommandListener {

    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final Inbox inbox;
    private final Outbox outbox;
    private final Holds holds;
    private final CatalogRepository catalog;

    InventoryCommandListener(JsonMapper json, TransactionTemplate tx, Inbox inbox, Outbox outbox, Holds holds,
            CatalogRepository catalog) {
        this.json = json;
        this.tx = tx;
        this.inbox = inbox;
        this.outbox = outbox;
        this.holds = holds;
        this.catalog = catalog;
    }

    @KafkaListener(topics = Topics.INVENTORY_COMMANDS, groupId = "inventory-service")
    void on(String payload) {
        InventoryCommand command = json.readValue(payload, InventoryCommand.class);
        tx.executeWithoutResult(status -> {
            if (!inbox.firstTime(command.messageId())) {
                return;
            }
            InventoryEvent reply = switch (command) {
                case HoldTickets hold -> answer(hold);
            };
            outbox.add(Topics.INVENTORY_EVENTS, InventoryEvent.class, reply);
        });
    }

    private InventoryEvent answer(HoldTickets command) {
        UUID messageId = UUID.randomUUID();
        // Checked here because a failed insert would abort the whole transaction, inbox entry included.
        if (!holds.allowedQuantity(command.quantity())) {
            return new HoldRejected(messageId, command.orderId(), Reason.INVALID_QUANTITY);
        }
        if (catalog.category(command.categoryId()).isEmpty()) {
            return new HoldRejected(messageId, command.orderId(), Reason.UNKNOWN_CATEGORY);
        }
        Hold hold = holds.hold(command.orderId(), command.categoryId(), command.quantity());
        if (hold.status() == HoldStatus.REJECTED) {
            return new HoldRejected(messageId, command.orderId(), Reason.SOLD_OUT);
        }
        return new TicketsHeld(messageId, command.orderId(), hold.expiresAt());
    }
}
