package io.github.felixsimbolon.rebut.inventory.hold;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.ConfirmHold;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.HoldTickets;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.ReleaseHold;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.ConfirmTooLate;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldConfirmed;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected.Reason;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.Category;
import io.github.felixsimbolon.rebut.inventory.hold.Holds.ConfirmResult;
import io.github.felixsimbolon.rebut.messaging.Inbox;
import io.github.felixsimbolon.rebut.messaging.Outbox;
import io.github.felixsimbolon.rebut.messaging.Traces;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Header;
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
    private final Traces traces;

    InventoryCommandListener(JsonMapper json, TransactionTemplate tx, Inbox inbox, Outbox outbox, Holds holds,
            CatalogRepository catalog, Traces traces) {
        this.json = json;
        this.tx = tx;
        this.inbox = inbox;
        this.outbox = outbox;
        this.holds = holds;
        this.catalog = catalog;
        this.traces = traces;
    }

    @KafkaListener(topics = Topics.INVENTORY_COMMANDS, groupId = "inventory-service")
    void on(String payload, @Header(name = Traces.HEADER, required = false) String traceparent) {
        InventoryCommand command = json.readValue(payload, InventoryCommand.class);
        traces.continueFrom(Topics.INVENTORY_COMMANDS + " process", traceparent, () -> handle(command));
    }

    private void handle(InventoryCommand command) {
        tx.executeWithoutResult(status -> {
            if (!inbox.firstTime(command.messageId())) {
                return;
            }
            Optional<InventoryEvent> reply = switch (command) {
                case HoldTickets hold -> Optional.of(answer(hold));
                case ConfirmHold confirm -> Optional.of(answer(confirm));
                case ReleaseHold release -> {
                    holds.release(release.orderId());
                    yield Optional.empty();
                }
            };
            reply.ifPresent(event -> outbox.add(Topics.INVENTORY_EVENTS, InventoryEvent.class, event));
        });
    }

    private InventoryEvent answer(ConfirmHold command) {
        UUID messageId = UUID.randomUUID();
        if (holds.confirm(command.orderId()) == ConfirmResult.CONFIRMED) {
            return new HoldConfirmed(messageId, command.orderId());
        }
        return new ConfirmTooLate(messageId, command.orderId());
    }

    private InventoryEvent answer(HoldTickets command) {
        UUID messageId = UUID.randomUUID();
        // Checked here because a failed insert would abort the whole transaction, inbox entry included.
        List<UUID> seatIds = command.seatIds();
        if (!holds.allowedQuantity(command.quantity())
                || !seatIds.isEmpty() && seatIds.size() != command.quantity()) {
            return new HoldRejected(messageId, command.orderId(), Reason.INVALID_QUANTITY);
        }
        if (new HashSet<>(seatIds).size() != seatIds.size()) {
            return new HoldRejected(messageId, command.orderId(), Reason.INVALID_SEATS);
        }
        Optional<Category> category = catalog.category(command.categoryId());
        if (category.isEmpty()) {
            return new HoldRejected(messageId, command.orderId(), Reason.UNKNOWN_CATEGORY);
        }
        Hold hold = holds.hold(command.orderId(), command.categoryId(), command.quantity(),
                new SeatChoice(seatIds, !Boolean.FALSE.equals(command.together())));
        if (hold.status() == HoldStatus.REJECTED) {
            return new HoldRejected(messageId, command.orderId(), hold.rejection());
        }
        return new TicketsHeld(messageId, command.orderId(), hold.expiresAt(),
                category.get().price() * hold.quantity(), hold.seats(),
                catalog.eventOfCategory(command.categoryId()).orElse(null));
    }
}
