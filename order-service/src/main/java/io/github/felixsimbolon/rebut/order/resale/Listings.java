package io.github.felixsimbolon.rebut.order.resale;

import io.github.felixsimbolon.rebut.order.tickets.Refusal;
import io.github.felixsimbolon.rebut.order.tickets.TicketView;
import io.github.felixsimbolon.rebut.order.tickets.Tickets;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Offering tickets for resale, and what is on offer for an event. */
@Service
class Listings {

    static final int PUBLIC_LIMIT = 200;

    /** What anyone may see of a listing. The seller is left out. */
    record Offer(UUID listingId, UUID categoryId, String seat, long price, long faceValue) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Tickets tickets;

    Listings(JdbcClient jdbc, TransactionTemplate tx, Clock clock, Tickets tickets) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.clock = clock;
        this.tickets = tickets;
    }

    /** ACTIVE to LISTED, with the listing row in the same transaction. */
    TicketView list(UUID ticketId, String sellerId, long price, String email) {
        return tx.execute(status -> {
            UUID eventId = tickets.markListed(ticketId, sellerId, price);
            jdbc.sql("""
                            INSERT INTO listing (ticket_id, event_id, seller_id, price, seller_email, status,
                                created_at, updated_at)
                            VALUES (:ticketId, :eventId, :seller, :price, :email, 'LISTED', :now, :now)
                            """)
                    .param("ticketId", ticketId)
                    .param("eventId", eventId)
                    .param("seller", sellerId)
                    .param("price", price)
                    .param("email", email, java.sql.Types.VARCHAR)
                    .param("now", now())
                    .update();
            return tickets.find(ticketId, sellerId).orElseThrow();
        });
    }

    /** Takes a listing off sale. A listing a buyer is paying for stays until that ends. */
    TicketView cancel(UUID ticketId, String sellerId) {
        return tx.execute(status -> {
            int cancelled = jdbc.sql("""
                            UPDATE listing SET status = 'CANCELLED', updated_at = :now
                            WHERE ticket_id = :ticketId AND seller_id = :seller AND status = 'LISTED'
                            """)
                    .param("now", now())
                    .param("ticketId", ticketId)
                    .param("seller", sellerId)
                    .update();
            if (cancelled == 0) {
                TicketView ticket = tickets.find(ticketId, sellerId)
                        .orElseThrow(() -> Refusal.notFound("Ticket " + ticketId + " not found"));
                throw Refusal.conflict(ticket.listing() != null && ticket.listing().reserved()
                        ? "A buyer is paying for this ticket; wait for that to end"
                        : "This ticket is not listed");
            }
            tickets.unlist(ticketId, sellerId);
            return tickets.find(ticketId, sellerId).orElseThrow();
        });
    }

    /** Cheapest first. A listing a buyer is paying for is not shown. */
    List<Offer> onSale(UUID eventId) {
        return jdbc.sql("""
                        SELECT l.id AS listing_id, t.category_id, t.seat, l.price, t.face_value
                        FROM listing l JOIN ticket t ON t.id = l.ticket_id
                        WHERE l.event_id = :eventId AND l.status = 'LISTED'
                        ORDER BY l.price, l.created_at
                        LIMIT :limit
                        """)
                .param("eventId", eventId)
                .param("limit", PUBLIC_LIMIT)
                .query(Offer.class)
                .list();
    }

    private OffsetDateTime now() {
        return clock.instant().atOffset(ZoneOffset.UTC);
    }
}
