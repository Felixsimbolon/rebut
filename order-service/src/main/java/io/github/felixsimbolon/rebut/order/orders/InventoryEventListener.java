package io.github.felixsimbolon.rebut.order.orders;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.ConfirmTooLate;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldConfirmed;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldExpired;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import io.github.felixsimbolon.rebut.messaging.Inbox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Component
class InventoryEventListener {

    private static final Logger log = LoggerFactory.getLogger(InventoryEventListener.class);

    private final Orders orders;
    private final Inbox inbox;
    private final TransactionTemplate tx;
    private final JsonMapper json;

    InventoryEventListener(Orders orders, Inbox inbox, TransactionTemplate tx, JsonMapper json) {
        this.orders = orders;
        this.inbox = inbox;
        this.tx = tx;
        this.json = json;
    }

    @KafkaListener(topics = Topics.INVENTORY_EVENTS, groupId = "order-service")
    void onMessage(String payload) {
        InventoryEvent event = json.readValue(payload, InventoryEvent.class);
        tx.executeWithoutResult(status -> {
            if (!inbox.firstTime(event.messageId())) {
                return;
            }
            boolean applied = switch (event) {
                case TicketsHeld held -> orders.markHeld(held.orderId(), held.expiresAt());
                case HoldRejected rejected -> switch (rejected.reason()) {
                    case SOLD_OUT -> orders.markSoldOut(rejected.orderId());
                    case UNKNOWN_CATEGORY, INVALID_QUANTITY ->
                            orders.markFailed(rejected.orderId(), rejected.reason().name());
                };
                case HoldExpired expired -> orders.markExpired(expired.orderId());
                // Payment does not exist yet, so nothing asks for a confirm.
                case HoldConfirmed confirmed -> false;
                case ConfirmTooLate tooLate -> false;
            };
            if (!applied) {
                log.info("Ignored {} for order {}: the order is not in a status this event can change",
                        event.getClass().getSimpleName(), event.orderId());
            }
        });
    }
}
