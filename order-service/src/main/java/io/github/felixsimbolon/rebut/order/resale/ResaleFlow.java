package io.github.felixsimbolon.rebut.order.resale;

import static io.github.felixsimbolon.rebut.order.resale.ResaleStatus.COMPLETED;
import static io.github.felixsimbolon.rebut.order.resale.ResaleStatus.EXPIRED;
import static io.github.felixsimbolon.rebut.order.resale.ResaleStatus.PAYING;
import static io.github.felixsimbolon.rebut.order.resale.ResaleStatus.PAYMENT_CHECKING;
import static io.github.felixsimbolon.rebut.order.resale.ResaleStatus.PAYMENT_FAILED;
import static io.github.felixsimbolon.rebut.order.resale.ResaleStatus.PAYOUT_PENDING;
import static io.github.felixsimbolon.rebut.order.resale.ResaleStatus.REFUNDED;
import static io.github.felixsimbolon.rebut.order.resale.ResaleStatus.REFUND_PENDING;
import static io.github.felixsimbolon.rebut.order.resale.ResaleStatus.TRANSFERRING;

import io.github.felixsimbolon.rebut.contracts.Queues;
import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.PayoutSeller;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.RefundPayment;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentRefunded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentUnknown;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PayoutCompleted;
import io.github.felixsimbolon.rebut.contracts.payment.Purpose;
import io.github.felixsimbolon.rebut.messaging.Outbox;
import io.github.felixsimbolon.rebut.order.resale.Purchases.Purchase;
import io.github.felixsimbolon.rebut.order.tickets.Tickets;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every rule of the resale saga: which payment event moves a purchase from which status, and what is asked of
 * Payment next. The platform holds the buyer's money until the ticket is theirs (escrow); only then is the seller
 * paid. Runs inside the listener's transaction, after the inbox check.
 */
@Component
public class ResaleFlow {

    private static final Logger log = LoggerFactory.getLogger(ResaleFlow.class);

    private final Purchases purchases;
    private final Tickets tickets;
    private final JdbcClient jdbc;
    private final Outbox outbox;
    private final Clock clock;

    ResaleFlow(Purchases purchases, Tickets tickets, JdbcClient jdbc, Outbox outbox, Clock clock) {
        this.purchases = purchases;
        this.tickets = tickets;
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void on(PaymentEvent event) {
        UUID id = event.orderId();
        boolean applied = switch (event) {
            case PaymentSucceeded _ -> paymentSucceeded(id);
            case PaymentUnknown _ -> purchases.move(id, PAYMENT_CHECKING, PAYING);
            case PaymentFailed failed -> switch (failed.reason()) {
                case DECLINED, BANK_UNAVAILABLE ->
                        purchases.move(id, PAYMENT_FAILED, PAYING, PAYMENT_CHECKING) && backOnSale(id);
                case TOO_LATE -> purchases.move(id, EXPIRED, PAYING, PAYMENT_CHECKING) && backOnSale(id);
            };
            case PaymentRefunded _ -> purchases.move(id, REFUNDED, REFUND_PENDING);
            case PayoutCompleted _ -> purchases.move(id, COMPLETED, PAYOUT_PENDING) && tellSeller(id);
        };
        if (!applied) {
            log.info("Ignored {} for resale {}: the purchase is not in a status this event can change",
                    event.getClass().getSimpleName(), id);
        }
    }

    /**
     * The money is in. A live reservation gets the ticket. Money that arrives after the reservation ran out gets it
     * only if the same listing is still on sale; otherwise it is refunded.
     */
    private boolean paymentSucceeded(UUID id) {
        Purchase purchase = purchases.lock(id).orElse(null);
        if (purchase == null) {
            return false;
        }
        return switch (purchase.status()) {
            case PAYING, PAYMENT_CHECKING -> {
                if (!sell(purchase.listingId(), "RESERVED")) {
                    throw new IllegalStateException("Listing " + purchase.listingId() + " is not reserved for resale " + id);
                }
                yield handOver(purchase);
            }
            case EXPIRED -> {
                if (sell(purchase.listingId(), "LISTED")) {
                    yield handOver(purchase);
                }
                purchases.move(id, REFUND_PENDING, EXPIRED);
                yield send(new RefundPayment(UUID.randomUUID(), id, Purpose.RESALE));
            }
            default -> false;
        };
    }

    /** Moves the ticket, and only in that same transaction asks for the seller to be paid. */
    private boolean handOver(Purchase purchase) {
        UUID id = purchase.id();
        purchases.move(id, TRANSFERRING, PAYING, PAYMENT_CHECKING, EXPIRED);
        tickets.moveToBuyer(purchase.ticketId(), purchase.sellerId(), purchase.buyerId(), id);
        purchases.move(id, PAYOUT_PENDING, TRANSFERRING);
        notify(NotificationJob.Kind.RESALE_BOUGHT, purchase, purchase.buyerId(), purchase.buyerEmail());
        return send(new PayoutSeller(UUID.randomUUID(), id, purchase.amount(), purchase.sellerId()));
    }

    private boolean sell(UUID listingId, String from) {
        return jdbc.sql("UPDATE listing SET status = 'SOLD', updated_at = :now WHERE id = :id AND status = :from")
                .param("now", clock.instant().atOffset(ZoneOffset.UTC))
                .param("id", listingId)
                .param("from", from)
                .update() == 1;
    }

    private boolean backOnSale(UUID purchaseId) {
        jdbc.sql("""
                        UPDATE listing SET status = 'LISTED', updated_at = :now
                        WHERE status = 'RESERVED' AND id = (SELECT listing_id FROM resale_purchase WHERE id = :id)
                        """)
                .param("now", clock.instant().atOffset(ZoneOffset.UTC))
                .param("id", purchaseId)
                .update();
        return true;
    }

    private boolean tellSeller(UUID purchaseId) {
        Purchase purchase = purchases.find(purchaseId).orElseThrow();
        notify(NotificationJob.Kind.RESALE_SOLD, purchase, purchase.sellerId(), purchase.sellerEmail());
        return true;
    }

    private void notify(NotificationJob.Kind kind, Purchase purchase, String to, String email) {
        outbox.addJob(Queues.NOTIFICATION_JOBS, new NotificationJob(UUID.randomUUID(), purchase.id(), to, kind,
                clock.instant(), purchase.categoryId(), 1, email));
    }

    private boolean send(PaymentCommand command) {
        outbox.add(Topics.PAYMENT_COMMANDS, PaymentCommand.class, command);
        return true;
    }
}
