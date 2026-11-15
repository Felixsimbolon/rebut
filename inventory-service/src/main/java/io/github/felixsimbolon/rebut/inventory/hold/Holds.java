package io.github.felixsimbolon.rebut.inventory.hold;

import io.github.felixsimbolon.rebut.inventory.InventoryProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class Holds {

    private record Placed(Hold hold, Counter outcome) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final InventoryProperties properties;
    private final Counter held;
    private final Counter rejected;
    private final Counter repeated;

    public Holds(JdbcClient jdbc, TransactionTemplate tx, Clock clock, InventoryProperties properties,
            MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.clock = clock;
        this.properties = properties;
        this.held = holdCounter(metrics, "held");
        this.rejected = holdCounter(metrics, "rejected");
        this.repeated = holdCounter(metrics, "repeat");
    }

    /**
     * Sets tickets aside for an order, or records that there were not enough.
     * Calling it again for the same order returns the stored hold and changes nothing.
     */
    public boolean allowedQuantity(int quantity) {
        return quantity >= 1 && quantity <= properties.maxTicketsPerOrder();
    }

    public Hold hold(UUID orderId, UUID categoryId, int quantity) {
        if (!allowedQuantity(quantity)) {
            throw new IllegalArgumentException(
                    "Quantity must be between 1 and " + properties.maxTicketsPerOrder() + ", was " + quantity);
        }
        try {
            Placed placed = tx.execute(status -> holdInTransaction(orderId, categoryId, quantity));
            placed.outcome().increment();
            return placed.hold();
        } catch (DataIntegrityViolationException e) {
            throw new IllegalArgumentException("Unknown ticket category " + categoryId, e);
        }
    }

    private Placed holdInTransaction(UUID orderId, UUID categoryId, int quantity) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(properties.holdDuration());

        // A concurrent duplicate blocks on the unique index here, then sees the first one's row.
        int claimed = jdbc.sql("""
                        INSERT INTO hold (order_id, category_id, quantity, status, expires_at, created_at, updated_at)
                        VALUES (:orderId, :categoryId, :quantity, 'HELD', :expiresAt, :now, :now)
                        ON CONFLICT (order_id) DO NOTHING
                        """)
                .param("orderId", orderId)
                .param("categoryId", categoryId)
                .param("quantity", quantity)
                .param("expiresAt", utc(expiresAt))
                .param("now", utc(now))
                .update();
        if (claimed == 0) {
            return new Placed(find(orderId).orElseThrow(), repeated);
        }

        // The hot row goes last, so its lock is held only until the commit that follows.
        int taken = jdbc.sql("""
                        UPDATE ticket_category SET available = available - :quantity
                        WHERE id = :categoryId AND available >= :quantity
                        """)
                .param("quantity", quantity)
                .param("categoryId", categoryId)
                .update();
        if (taken == 1) {
            return new Placed(new Hold(orderId, categoryId, quantity, HoldStatus.HELD, expiresAt), held);
        }

        jdbc.sql("UPDATE hold SET status = 'REJECTED', expires_at = NULL WHERE order_id = :orderId")
                .param("orderId", orderId)
                .update();
        return new Placed(new Hold(orderId, categoryId, quantity, HoldStatus.REJECTED, null), rejected);
    }

    private static Counter holdCounter(MeterRegistry metrics, String outcome) {
        return Counter.builder("inventory.holds")
                .description("Hold requests by outcome: held, rejected (sold out), or repeat of an earlier request")
                .tag("outcome", outcome)
                .register(metrics);
    }

    public enum ConfirmResult {
        CONFIRMED,
        /** Released or expired before the confirm arrived. The payment has to be refunded. */
        TOO_LATE,
        /** The hold was rejected, so there is nothing to confirm. */
        NOT_HELD,
        NOT_FOUND
    }

    public enum ReleaseResult {
        /** Nothing is held for the order any more, whether by this call or an earlier one. */
        RELEASED,
        ALREADY_CONFIRMED,
        NOT_FOUND
    }

    /**
     * Turns held tickets into sold ones. The status decides, not the clock: a hold past its
     * deadline can still be confirmed if the sweeper has not expired it yet.
     */
    public ConfirmResult confirm(UUID orderId) {
        int confirmed = jdbc.sql("""
                        UPDATE hold SET status = 'CONFIRMED', updated_at = :now
                        WHERE order_id = :orderId AND status = 'HELD'
                        """)
                .param("now", utc(clock.instant()))
                .param("orderId", orderId)
                .update();
        if (confirmed == 1) {
            return ConfirmResult.CONFIRMED;
        }
        // Every status other than HELD is final, so this read cannot race with another change.
        return find(orderId)
                .map(hold -> switch (hold.status()) {
                    case CONFIRMED -> ConfirmResult.CONFIRMED;
                    case RELEASED, EXPIRED -> ConfirmResult.TOO_LATE;
                    case REJECTED -> ConfirmResult.NOT_HELD;
                    case HELD -> throw new IllegalStateException("Hold for order " + orderId + " is still HELD");
                })
                .orElse(ConfirmResult.NOT_FOUND);
    }

    /** Gives held tickets back on request, for example after the bank declined. */
    public ReleaseResult release(UUID orderId) {
        return tx.execute(status -> {
            Optional<Hold> released = jdbc.sql("""
                            UPDATE hold SET status = 'RELEASED', updated_at = :now
                            WHERE order_id = :orderId AND status = 'HELD'
                            RETURNING order_id, category_id, quantity, status, expires_at
                            """)
                    .param("now", utc(clock.instant()))
                    .param("orderId", orderId)
                    .query(Holds::mapHold)
                    .optional();
            if (released.isPresent()) {
                giveBack(released.get().categoryId(), released.get().quantity());
                return ReleaseResult.RELEASED;
            }
            return find(orderId)
                    .map(hold -> hold.status() == HoldStatus.CONFIRMED ? ReleaseResult.ALREADY_CONFIRMED : ReleaseResult.RELEASED)
                    .orElse(ReleaseResult.NOT_FOUND);
        });
    }

    void giveBack(UUID categoryId, int quantity) {
        jdbc.sql("UPDATE ticket_category SET available = available + :quantity WHERE id = :categoryId")
                .param("quantity", quantity)
                .param("categoryId", categoryId)
                .update();
    }

    public Optional<Hold> find(UUID orderId) {
        return jdbc.sql("SELECT order_id, category_id, quantity, status, expires_at FROM hold WHERE order_id = :orderId")
                .param("orderId", orderId)
                .query(Holds::mapHold)
                .optional();
    }

    static Hold mapHold(ResultSet rs, int row) throws SQLException {
        OffsetDateTime expiresAt = rs.getObject("expires_at", OffsetDateTime.class);
        return new Hold(
                rs.getObject("order_id", UUID.class),
                rs.getObject("category_id", UUID.class),
                rs.getInt("quantity"),
                HoldStatus.valueOf(rs.getString("status")),
                expiresAt == null ? null : expiresAt.toInstant());
    }

    static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
