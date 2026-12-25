package io.github.felixsimbolon.rebut.order.tickets;

import io.github.felixsimbolon.rebut.contracts.Queues;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.messaging.Outbox;
import io.github.felixsimbolon.rebut.order.resale.ResaleProperties;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The ticket table and its ownership history. Every change of a ticket is one UPDATE guarded by its owner and
 * status, so two requests racing for one ticket cannot both win, and a ticket is never listed and on its way to
 * someone else at once.
 */
@Service
public class Tickets {

    /** What "My tickets" shows. */
    static final int LIST_LIMIT = 100;

    private static final String VIEW_QUERY = """
            SELECT t.id, t.order_id, t.event_id, t.category_id, t.seat, t.face_value, t.status, t.claim_expires_at,
                l.id AS listing_id, l.price, l.status AS listing_status
            FROM ticket t LEFT JOIN listing l ON l.ticket_id = t.id AND l.status IN ('LISTED', 'RESERVED')
            """;

    /** @param code shown once; only its hash is kept */
    public record Claim(UUID ticketId, String code, Instant expiresAt) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Outbox outbox;
    private final Clock clock;
    private final ClaimCodes codes;
    private final TicketProperties properties;
    private final ResaleProperties resale;

    Tickets(JdbcClient jdbc, TransactionTemplate tx, Outbox outbox, Clock clock, ClaimCodes codes,
            TicketProperties properties, ResaleProperties resale) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.outbox = outbox;
        this.clock = clock;
        this.codes = codes;
        this.properties = properties;
        this.resale = resale;
    }

    /**
     * One ticket per unit of a confirmed order, owned by its buyer, with the seat label for numbered seats.
     * The face value is the order's amount divided by its quantity, which is exact because the amount is
     * price times quantity. Runs in the caller's transaction; UNIQUE (order_id, unit) refuses a second issue.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void issue(UUID orderId) {
        OffsetDateTime now = now();
        jdbc.sql("""
                        INSERT INTO ticket (order_id, unit, category_id, event_id, seat, face_value, owner_id, status,
                            created_at, updated_at)
                        SELECT o.id, u.unit, o.category_id, o.event_id, (string_to_array(o.seats, E'\\n'))[u.unit],
                            o.amount / o.quantity, o.buyer_id, 'ACTIVE', :now, :now
                        FROM orders o CROSS JOIN LATERAL generate_series(1, o.quantity) AS u (unit)
                        WHERE o.id = :orderId
                        """)
                .param("orderId", orderId)
                .param("now", now)
                .update();
        jdbc.sql("""
                        INSERT INTO ticket_transfer (ticket_id, to_owner, reason, created_at)
                        SELECT id, owner_id, 'ISSUED', :now FROM ticket WHERE order_id = :orderId
                        """)
                .param("orderId", orderId)
                .param("now", now)
                .update();
    }

    public List<TicketView> ownedBy(String ownerId) {
        return jdbc.sql(VIEW_QUERY + "WHERE t.owner_id = :owner ORDER BY t.created_at DESC, t.order_id, t.unit LIMIT :limit")
                .param("owner", ownerId)
                .param("limit", LIST_LIMIT)
                .query(this::mapView)
                .list();
    }

    public Optional<TicketView> find(UUID ticketId, String ownerId) {
        return jdbc.sql(VIEW_QUERY + "WHERE t.id = :id AND t.owner_id = :owner")
                .param("id", ticketId)
                .param("owner", ownerId)
                .query(this::mapView)
                .optional();
    }

    /** ACTIVE to TRANSFER_PENDING. The code is returned here and nowhere else. */
    Claim startTransfer(UUID ticketId, String ownerId) {
        String code = codes.next();
        Instant now = clock.instant();
        Instant expiresAt = now.plus(properties.claimExpiry());
        int started = jdbc.sql("""
                        UPDATE ticket SET status = 'TRANSFER_PENDING', claim_code_hash = :hash,
                            claim_expires_at = :expiresAt, updated_at = :now
                        WHERE id = :id AND owner_id = :owner AND status = 'ACTIVE'
                        """)
                .param("hash", ClaimCodes.hash(code))
                .param("expiresAt", utc(expiresAt))
                .param("now", utc(now))
                .param("id", ticketId)
                .param("owner", ownerId)
                .update();
        if (started == 0) {
            throw notActive(ticketId, ownerId);
        }
        return new Claim(ticketId, code, expiresAt);
    }

    TicketView cancelTransfer(UUID ticketId, String ownerId) {
        int cancelled = jdbc.sql("""
                        UPDATE ticket SET status = 'ACTIVE', claim_code_hash = NULL, claim_expires_at = NULL,
                            updated_at = :now
                        WHERE id = :id AND owner_id = :owner AND status = 'TRANSFER_PENDING'
                        """)
                .param("now", now())
                .param("id", ticketId)
                .param("owner", ownerId)
                .update();
        if (cancelled == 0) {
            if (find(ticketId, ownerId).isEmpty()) {
                throw Refusal.notFound("Ticket " + ticketId + " not found");
            }
            throw Refusal.conflict("This ticket has no transfer waiting");
        }
        return find(ticketId, ownerId).orElseThrow();
    }

    /**
     * Gives the ticket of a claim code to the claimer. The owner changes in one UPDATE that also requires the same
     * owner, the same code and an unexpired claim, so of two claimers, or a claim against a cancel, one wins.
     * The new owner is notified, by mail too when {@code email} is given.
     */
    TicketView claim(String code, String claimerId, String email) {
        String hash = ClaimCodes.hash(code);
        return tx.execute(status -> {
            record Pending(UUID ticketId, String owner) {
            }
            Pending pending = jdbc.sql("SELECT id, owner_id FROM ticket WHERE claim_code_hash = :hash")
                    .param("hash", hash)
                    .query((rs, row) -> new Pending(rs.getObject("id", UUID.class), rs.getString("owner_id")))
                    .optional()
                    .orElseThrow(Tickets::deadCode);
            if (pending.owner().equals(claimerId)) {
                throw Refusal.conflict("This ticket is already yours; send the code to the person it is for");
            }
            OffsetDateTime now = now();
            int claimed = jdbc.sql("""
                            UPDATE ticket SET owner_id = :claimer, status = 'ACTIVE', claim_code_hash = NULL,
                                claim_expires_at = NULL, updated_at = :now
                            WHERE id = :id AND owner_id = :owner AND status = 'TRANSFER_PENDING'
                                AND claim_code_hash = :hash AND claim_expires_at > :now
                            """)
                    .param("claimer", claimerId)
                    .param("now", now)
                    .param("id", pending.ticketId())
                    .param("owner", pending.owner())
                    .param("hash", hash)
                    .update();
            if (claimed == 0) {
                throw deadCode();
            }
            UUID transferId = recordMove(pending.ticketId(), pending.owner(), claimerId, "TRANSFER", null);
            TicketView ticket = find(pending.ticketId(), claimerId).orElseThrow();
            outbox.addJob(Queues.NOTIFICATION_JOBS, new NotificationJob(UUID.randomUUID(), transferId, claimerId,
                    NotificationJob.Kind.TRANSFER_RECEIVED, clock.instant(), ticket.categoryId(), 1, email));
            return ticket;
        });
    }

    /** Puts tickets whose claim code ran out back to ACTIVE. Returns how many. */
    int expireClaims() {
        return jdbc.sql("""
                        UPDATE ticket SET status = 'ACTIVE', claim_code_hash = NULL, claim_expires_at = NULL,
                            updated_at = :now
                        WHERE status = 'TRANSFER_PENDING' AND claim_expires_at <= :now
                        """)
                .param("now", now())
                .update();
    }

    /**
     * ACTIVE to LISTED, refusing a price above the cap in the same statement. Runs in the caller's transaction.
     *
     * @return the event the listing is shown under
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID markListed(UUID ticketId, String ownerId, long price) {
        Optional<UUID> eventId = jdbc.sql("""
                        UPDATE ticket SET status = 'LISTED', updated_at = :now
                        WHERE id = :id AND owner_id = :owner AND status = 'ACTIVE' AND event_id IS NOT NULL
                            AND :price <= face_value * :percent / 100
                        RETURNING event_id
                        """)
                .param("now", now())
                .param("id", ticketId)
                .param("owner", ownerId)
                .param("price", price)
                .param("percent", resale.priceCapPercent())
                .query(UUID.class)
                .optional();
        if (eventId.isPresent()) {
            return eventId.get();
        }
        TicketView ticket = find(ticketId, ownerId)
                .orElseThrow(() -> Refusal.notFound("Ticket " + ticketId + " not found"));
        if (ticket.status() == TicketStatus.ACTIVE && price > ticket.maxResalePrice()) {
            throw Refusal.unprocessable("The price can be at most " + ticket.maxResalePrice() + " ("
                    + resale.priceCapPercent() + "% of the face value)");
        }
        // Only an order held before Order recorded the event has tickets without one.
        if (ticket.status() == TicketStatus.ACTIVE && ticket.eventId() == null) {
            throw Refusal.conflict("This ticket was bought before resale existed and cannot be listed");
        }
        throw notActive(ticketId, ownerId);
    }

    /** LISTED back to ACTIVE, after the caller took the listing off sale in the same transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void unlist(UUID ticketId, String ownerId) {
        jdbc.sql("UPDATE ticket SET status = 'ACTIVE', updated_at = :now WHERE id = :id AND owner_id = :owner AND status = 'LISTED'")
                .param("now", now())
                .param("id", ticketId)
                .param("owner", ownerId)
                .update();
    }

    /**
     * A resold ticket goes from the seller to the buyer. Runs in the caller's transaction, after it marked the
     * listing SOLD; UNIQUE (purchase_id) in the history refuses a second move for one purchase.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void moveToBuyer(UUID ticketId, String sellerId, String buyerId, UUID purchaseId) {
        int moved = jdbc.sql("""
                        UPDATE ticket SET owner_id = :buyer, status = 'ACTIVE', updated_at = :now
                        WHERE id = :id AND owner_id = :seller AND status = 'LISTED'
                        """)
                .param("buyer", buyerId)
                .param("now", now())
                .param("id", ticketId)
                .param("seller", sellerId)
                .update();
        if (moved != 1) {
            throw new IllegalStateException("Ticket " + ticketId + " is not listed by " + sellerId);
        }
        recordMove(ticketId, sellerId, buyerId, "RESALE", purchaseId);
    }

    /** One row of ownership history; returns its id. */
    private UUID recordMove(UUID ticketId, String from, String to, String reason, UUID purchaseId) {
        return jdbc.sql("""
                        INSERT INTO ticket_transfer (ticket_id, from_owner, to_owner, reason, purchase_id, created_at)
                        VALUES (:ticketId, :from, :to, :reason, :purchaseId, :now)
                        RETURNING id
                        """)
                .param("ticketId", ticketId)
                .param("from", from)
                .param("to", to)
                .param("reason", reason)
                .param("purchaseId", purchaseId, java.sql.Types.OTHER)
                .param("now", now())
                .query(UUID.class)
                .single();
    }

    /** Why an action that needs an ACTIVE ticket of this owner found none. */
    private Refusal notActive(UUID ticketId, String ownerId) {
        TicketStatus status = find(ticketId, ownerId)
                .orElseThrow(() -> Refusal.notFound("Ticket " + ticketId + " not found"))
                .status();
        return Refusal.conflict(switch (status) {
            case TRANSFER_PENDING -> "This ticket has a transfer waiting to be claimed; cancel it first";
            case LISTED -> "This ticket is listed for resale; cancel the listing first";
            // It was busy a moment ago and is free now.
            case ACTIVE -> "This ticket changed while you were asking; try again";
        });
    }

    private static Refusal deadCode() {
        return Refusal.notFound("This claim code does not work: it was used, cancelled or has expired");
    }

    private TicketView mapView(ResultSet rs, int row) throws SQLException {
        OffsetDateTime claimExpiresAt = rs.getObject("claim_expires_at", OffsetDateTime.class);
        long faceValue = rs.getLong("face_value");
        UUID listingId = rs.getObject("listing_id", UUID.class);
        TicketView.OwnListing listing = listingId == null ? null
                : new TicketView.OwnListing(listingId, rs.getLong("price"), "RESERVED".equals(rs.getString("listing_status")));
        return new TicketView(rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class),
                rs.getObject("event_id", UUID.class), rs.getObject("category_id", UUID.class), rs.getString("seat"),
                faceValue, TicketStatus.valueOf(rs.getString("status")),
                claimExpiresAt == null ? null : claimExpiresAt.toInstant(), resale.maxPrice(faceValue), listing);
    }

    private OffsetDateTime now() {
        return utc(clock.instant());
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
