package io.github.felixsimbolon.rebut.order.orders;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent;
import io.github.felixsimbolon.rebut.messaging.Inbox;
import io.github.felixsimbolon.rebut.messaging.Traces;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Reads what Inventory and Payment report, skips repeats, and hands the rest to PurchaseFlow in one transaction. */
@Component
class EventListener {

    private final PurchaseFlow flow;
    private final Inbox inbox;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final Traces traces;

    EventListener(PurchaseFlow flow, Inbox inbox, TransactionTemplate tx, JsonMapper json, Traces traces) {
        this.flow = flow;
        this.inbox = inbox;
        this.tx = tx;
        this.json = json;
        this.traces = traces;
    }

    @KafkaListener(topics = Topics.INVENTORY_EVENTS, groupId = "order-service")
    void onInventoryEvent(String payload, @Header(name = Traces.HEADER, required = false) String traceparent) {
        InventoryEvent event = json.readValue(payload, InventoryEvent.class);
        traces.continueFrom(Topics.INVENTORY_EVENTS + " process", traceparent, () -> tx.executeWithoutResult(status -> {
            if (inbox.firstTime(event.messageId())) {
                flow.on(event);
            }
        }));
    }

    @KafkaListener(topics = Topics.PAYMENT_EVENTS, groupId = "order-service")
    void onPaymentEvent(String payload, @Header(name = Traces.HEADER, required = false) String traceparent) {
        PaymentEvent event = json.readValue(payload, PaymentEvent.class);
        traces.continueFrom(Topics.PAYMENT_EVENTS + " process", traceparent, () -> tx.executeWithoutResult(status -> {
            if (inbox.firstTime(event.messageId())) {
                flow.on(event);
            }
        }));
    }
}
