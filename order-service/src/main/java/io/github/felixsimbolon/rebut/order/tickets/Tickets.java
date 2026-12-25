package io.github.felixsimbolon.rebut.order.tickets;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The ticket table and its ownership history. Every change of a ticket is one UPDATE guarded by owner and status. */
@Service
public class Tickets {

    private final JdbcClient jdbc;
    private final Clock clock;

    Tickets(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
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

    private OffsetDateTime now() {
        return clock.instant().atOffset(ZoneOffset.UTC);
    }
}
