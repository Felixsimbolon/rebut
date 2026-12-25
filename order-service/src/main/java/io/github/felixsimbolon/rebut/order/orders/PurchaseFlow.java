package io.github.felixsimbolon.rebut.order.orders;

import static io.github.felixsimbolon.rebut.order.orders.OrderStatus.CONFIRMED;
import static io.github.felixsimbolon.rebut.order.orders.OrderStatus.CONFIRMING;
import static io.github.felixsimbolon.rebut.order.orders.OrderStatus.EXPIRED;
import static io.github.felixsimbolon.rebut.order.orders.OrderStatus.HELD;
import static io.github.felixsimbolon.rebut.order.orders.OrderStatus.PAYING;
import static io.github.felixsimbolon.rebut.order.orders.OrderStatus.PAYMENT_CHECKING;
import static io.github.felixsimbolon.rebut.order.orders.OrderStatus.PAYMENT_FAILED;
import static io.github.felixsimbolon.rebut.order.orders.OrderStatus.PENDING;
import static io.github.felixsimbolon.rebut.order.orders.OrderStatus.REFUNDED;
import static io.github.felixsimbolon.rebut.order.orders.OrderStatus.REFUND_PENDING;
import static io.github.felixsimbolon.rebut.order.orders.OrderStatus.SOLD_OUT;

import io.github.felixsimbolon.rebut.contracts.Message;
import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.ConfirmHold;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.ReleaseHold;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.ConfirmTooLate;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldConfirmed;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldExpired;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.RefundPayment;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentRefunded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentUnknown;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PayoutCompleted;
import io.github.felixsimbolon.rebut.messaging.Outbox;
import io.github.felixsimbolon.rebut.order.tickets.Tickets;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Every rule of the purchase saga: which event moves an order from which status, and what is
 * asked of the other services next. Runs inside the listener's transaction, after the inbox check.
 * CANCELLED is in no list of starting statuses below, so a late event for a cancelled order changes nothing.
 */
@Component
class PurchaseFlow {

    private static final Logger log = LoggerFactory.getLogger(PurchaseFlow.class);

    private final Orders orders;
    private final Outbox outbox;
    private final Tickets tickets;

    PurchaseFlow(Orders orders, Outbox outbox, Tickets tickets) {
        this.orders = orders;
        this.outbox = outbox;
        this.tickets = tickets;
    }

    void on(InventoryEvent event) {
        UUID id = event.orderId();
        boolean applied = switch (event) {
            case TicketsHeld held ->
                    orders.markHeld(id, held.expiresAt(), held.amount(), held.seats(), held.eventId());
            case HoldRejected rejected -> switch (rejected.reason()) {
                case SOLD_OUT -> orders.transition(id, SOLD_OUT, PENDING);
                case UNKNOWN_CATEGORY, INVALID_QUANTITY, SEATS_TAKEN, NO_ADJACENT_SEATS, INVALID_SEATS ->
                        orders.markFailed(id, rejected.reason().name());
            };
            // Not from CONFIRMING: the confirm is already on its way and Inventory decides.
            // From PENDING too, so an expiry that overtakes its TicketsHeld cannot leave the order HELD forever.
            case HoldExpired _ -> orders.transition(id, EXPIRED, PENDING, HELD, PAYING, PAYMENT_CHECKING);
            case HoldConfirmed _ -> orders.transition(id, CONFIRMED, CONFIRMING) && issueTickets(id);
            case ConfirmTooLate _ -> orders.transition(id, REFUND_PENDING, CONFIRMING, EXPIRED)
                    && send(Topics.PAYMENT_COMMANDS, PaymentCommand.class, new RefundPayment(UUID.randomUUID(), id));
        };
        logIfIgnored(event, applied);
    }

    void on(PaymentEvent event) {
        UUID id = event.orderId();
        boolean applied = switch (event) {
            case PaymentSucceeded _ -> paymentSucceeded(id);
            case PaymentUnknown _ -> orders.transition(id, PAYMENT_CHECKING, PAYING);
            case PaymentFailed failed -> switch (failed.reason()) {
                case DECLINED, BANK_UNAVAILABLE -> orders.transition(id, PAYMENT_FAILED, PAYING, PAYMENT_CHECKING)
                        && send(Topics.INVENTORY_COMMANDS, InventoryCommand.class, new ReleaseHold(UUID.randomUUID(), id));
                case TOO_LATE -> orders.transition(id, EXPIRED, PAYING, PAYMENT_CHECKING)
                        && send(Topics.INVENTORY_COMMANDS, InventoryCommand.class, new ReleaseHold(UUID.randomUUID(), id));
            };
            case PaymentRefunded _ -> orders.transition(id, REFUNDED, REFUND_PENDING);
            // Only a resale pays anyone out, and resale events go to ResaleFlow.
            case PayoutCompleted _ -> false;
        };
        logIfIgnored(event, applied);
    }

    /**
     * Money moved, so Inventory always gets asked to confirm, even for an order that already expired.
     * Inventory is the referee: it confirms, or answers ConfirmTooLate and the order is refunded.
     */
    private boolean paymentSucceeded(UUID id) {
        boolean confirming = orders.transition(id, CONFIRMING, PAYING, PAYMENT_CHECKING);
        boolean expiredWhilePaying = !confirming && orders.find(id)
                .map(order -> order.status() == EXPIRED && order.paymentMethod() != null)
                .orElse(false);
        if (confirming || expiredWhilePaying) {
            return send(Topics.INVENTORY_COMMANDS, InventoryCommand.class, new ConfirmHold(UUID.randomUUID(), id));
        }
        return false;
    }

    /** Same transaction as the CONFIRMED update, so an order is never confirmed without its tickets or ticketed twice. */
    private boolean issueTickets(UUID id) {
        tickets.issue(id);
        return true;
    }

    private <T extends Message> boolean send(String topic, Class<T> type, T message) {
        outbox.add(topic, type, message);
        return true;
    }

    private static void logIfIgnored(Message event, boolean applied) {
        if (!applied) {
            log.info("Ignored {} for order {}: the order is not in a status this event can change",
                    event.getClass().getSimpleName(), event.orderId());
        }
    }
}
