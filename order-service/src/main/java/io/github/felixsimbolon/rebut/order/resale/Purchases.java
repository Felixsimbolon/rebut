package io.github.felixsimbolon.rebut.order.resale;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.ChargePayment;
import io.github.felixsimbolon.rebut.contracts.payment.Purpose;
import io.github.felixsimbolon.rebut.messaging.Outbox;
import io.github.felixsimbolon.rebut.order.tickets.Refusal;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The resale_purchase table and what a buyer does with it. As for orders, every status change is one UPDATE guarded
 * by the statuses it may start from.
 */
@Service
class Purchases {

    static final int LIST_LIMIT = 50;

    private static final String SELECT = """
            SELECT p.id, p.listing_id, p.buyer_id, p.status, p.amount, p.reserved_until, p.payment_method,
                p.buyer_email, l.ticket_id, l.seller_id, l.seller_email, l.event_id, t.category_id, t.seat
            FROM resale_purchase p JOIN listing l ON l.id = p.listing_id JOIN ticket t ON t.id = l.ticket_id
            """;

    /** A purchase with what the saga needs from its listing and ticket. */
    record Purchase(UUID id, UUID listingId, String buyerId, ResaleStatus status, long amount, Instant reservedUntil,
            String paymentMethod, String buyerEmail, UUID ticketId, String sellerId, String sellerEmail, UUID eventId,
            UUID categoryId, String seat) {
    }

    /** @param created false when the buyer's Idempotency-Key had already made this purchase */
    record Reserved(Purchase purchase, boolean created) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Outbox outbox;
    private final Clock clock;
    private final ResaleProperties properties;
    private final Map<ResaleStatus, Counter> transitions = new EnumMap<>(ResaleStatus.class);

    Purchases(JdbcClient jdbc, TransactionTemplate tx, Outbox outbox, Clock clock, ResaleProperties properties,
            MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.outbox = outbox;
        this.clock = clock;
        this.properties = properties;
        for (ResaleStatus status : ResaleStatus.values()) {
            transitions.put(status, Counter.builder("resale.transitions")
                    .description("Resale purchases that changed to a status")
                    .tag("to", status.name())
                    .register(metrics));
        }
    }

    /**
     * Holds a listing for this buyer until the reservation runs out. The LISTED to RESERVED update lets one of two
     * buyers through. A repeat with the same Idempotency-Key gets the first purchase back.
     */
    Reserved reserve(UUID listingId, String buyerId, String idempotencyKey, String email) {
        return tx.execute(status -> {
            Optional<Purchase> earlier = byKey(buyerId, idempotencyKey);
            if (earlier.isPresent()) {
                return repeat(earlier.get(), listingId);
            }
            Instant now = clock.instant();
            Optional<Long> price = jdbc.sql("""
                            UPDATE listing SET status = 'RESERVED', updated_at = :now
                            WHERE id = :id AND status = 'LISTED' AND seller_id <> :buyer
                            RETURNING price
                            """)
                    .param("now", utc(now))
                    .param("id", listingId)
                    .param("buyer", buyerId)
                    .query(Long.class)
                    .optional();
            if (price.isEmpty()) {
                // A duplicate of this request may have committed while this one waited for the listing row.
                Optional<Purchase> duplicate = byKey(buyerId, idempotencyKey);
                if (duplicate.isPresent()) {
                    return repeat(duplicate.get(), listingId);
                }
                throw unavailable(listingId, buyerId);
            }
            UUID id = jdbc.sql("""
                            INSERT INTO resale_purchase (listing_id, buyer_id, idempotency_key, amount, status,
                                reserved_until, buyer_email, created_at, updated_at)
                            VALUES (:listingId, :buyer, :key, :amount, 'RESERVED', :until, :email, :now, :now)
                            RETURNING id
                            """)
                    .param("listingId", listingId)
                    .param("buyer", buyerId)
                    .param("key", idempotencyKey)
                    .param("amount", price.get())
                    .param("until", utc(now.plus(properties.reservationDuration())))
                    .param("email", email, Types.VARCHAR)
                    .param("now", utc(now))
                    .query(UUID.class)
                    .single();
            transitions.get(ResaleStatus.RESERVED).increment();
            return new Reserved(find(id).orElseThrow(), true);
        });
    }

    /**
     * Starts the payment of a reserved listing. Asking again after it started returns the purchase as it is, so a
     * retry never charges twice. Payment refuses to start the charge once the reservation has run out.
     */
    Purchase pay(UUID purchaseId, String buyerId, String paymentMethod) {
        return tx.execute(status -> {
            Purchase found = find(purchaseId, buyerId)
                    .orElseThrow(() -> Refusal.notFound("Resale " + purchaseId + " not found"));
            if (found.paymentMethod() != null) {
                return found;
            }
            int started = jdbc.sql("""
                            UPDATE resale_purchase SET status = 'PAYING', payment_method = :method, updated_at = :now
                            WHERE id = :id AND status = 'RESERVED' AND reserved_until > :now
                            """)
                    .param("method", paymentMethod)
                    .param("now", utc(clock.instant()))
                    .param("id", purchaseId)
                    .update();
            Purchase purchase = find(purchaseId).orElseThrow();
            if (started == 1) {
                transitions.get(ResaleStatus.PAYING).increment();
                outbox.add(Topics.PAYMENT_COMMANDS, PaymentCommand.class, new ChargePayment(UUID.randomUUID(),
                        purchaseId, purchase.amount(), paymentMethod, purchase.reservedUntil(), Purpose.RESALE));
                return purchase;
            }
            if (purchase.paymentMethod() != null) {
                return purchase;
            }
            throw Refusal.conflict("This reservation has run out; reserve the ticket again if it is still listed");
        });
    }

    /** True when this call moved the purchase. */
    boolean move(UUID purchaseId, ResaleStatus to, ResaleStatus... from) {
        boolean moved = jdbc.sql("""
                        UPDATE resale_purchase SET status = :to, updated_at = :now
                        WHERE id = :id AND status IN (:from)
                        """)
                .param("to", to.name())
                .param("now", utc(clock.instant()))
                .param("id", purchaseId)
                .param("from", Arrays.stream(from).map(Enum::name).toList())
                .update() == 1;
        if (moved) {
            transitions.get(to).increment();
        }
        return moved;
    }

    /**
     * Gives up reservations past their deadline, payments still in flight included, and puts their listings back
     * on sale. Returns how many. Several copies of Order may run this; each skips rows another has locked.
     */
    int expire() {
        return tx.execute(status -> {
            List<UUID> listings = jdbc.sql("""
                            UPDATE resale_purchase SET status = 'EXPIRED', updated_at = :now
                            WHERE id IN (
                                SELECT id FROM resale_purchase
                                WHERE status IN ('RESERVED', 'PAYING', 'PAYMENT_CHECKING') AND reserved_until <= :now
                                ORDER BY reserved_until LIMIT 100
                                FOR UPDATE SKIP LOCKED)
                            RETURNING listing_id
                            """)
                    .param("now", utc(clock.instant()))
                    .query(UUID.class)
                    .list();
            listings.forEach(listingId -> {
                jdbc.sql("UPDATE listing SET status = 'LISTED', updated_at = :now WHERE id = :id AND status = 'RESERVED'")
                        .param("now", utc(clock.instant()))
                        .param("id", listingId)
                        .update();
                transitions.get(ResaleStatus.EXPIRED).increment();
            });
            return listings.size();
        });
    }

    /** Locks the purchase row until the transaction ends, so the sweeper and an event take turns. */
    Optional<Purchase> lock(UUID purchaseId) {
        return jdbc.sql(SELECT + "WHERE p.id = :id FOR UPDATE OF p")
                .param("id", purchaseId)
                .query(Purchases::map)
                .optional();
    }

    Optional<Purchase> find(UUID purchaseId) {
        return jdbc.sql(SELECT + "WHERE p.id = :id").param("id", purchaseId).query(Purchases::map).optional();
    }

    Optional<Purchase> find(UUID purchaseId, String buyerId) {
        return jdbc.sql(SELECT + "WHERE p.id = :id AND p.buyer_id = :buyer")
                .param("id", purchaseId)
                .param("buyer", buyerId)
                .query(Purchases::map)
                .optional();
    }

    List<Purchase> recent(String buyerId) {
        return jdbc.sql(SELECT + "WHERE p.buyer_id = :buyer ORDER BY p.created_at DESC, p.id DESC LIMIT :limit")
                .param("buyer", buyerId)
                .param("limit", LIST_LIMIT)
                .query(Purchases::map)
                .list();
    }

    private Optional<Purchase> byKey(String buyerId, String idempotencyKey) {
        return jdbc.sql(SELECT + "WHERE p.buyer_id = :buyer AND p.idempotency_key = :key")
                .param("buyer", buyerId)
                .param("key", idempotencyKey)
                .query(Purchases::map)
                .optional();
    }

    private static Reserved repeat(Purchase earlier, UUID listingId) {
        if (!earlier.listingId().equals(listingId)) {
            throw Refusal.unprocessable("This Idempotency-Key was used for another listing");
        }
        return new Reserved(earlier, false);
    }

    private Refusal unavailable(UUID listingId, String buyerId) {
        Optional<String> seller = jdbc.sql("SELECT seller_id FROM listing WHERE id = :id")
                .param("id", listingId)
                .query(String.class)
                .optional();
        if (seller.isEmpty()) {
            return Refusal.notFound("Listing " + listingId + " not found");
        }
        return Refusal.conflict(seller.get().equals(buyerId)
                ? "This is your own listing"
                : "This ticket is no longer for sale");
    }

    private static Purchase map(ResultSet rs, int row) throws SQLException {
        return new Purchase(rs.getObject("id", UUID.class), rs.getObject("listing_id", UUID.class),
                rs.getString("buyer_id"), ResaleStatus.valueOf(rs.getString("status")), rs.getLong("amount"),
                rs.getObject("reserved_until", OffsetDateTime.class).toInstant(), rs.getString("payment_method"),
                rs.getString("buyer_email"), rs.getObject("ticket_id", UUID.class), rs.getString("seller_id"),
                rs.getString("seller_email"), rs.getObject("event_id", UUID.class),
                rs.getObject("category_id", UUID.class), rs.getString("seat"));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
