package io.github.felixsimbolon.rebut.inventory.hold;

import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected.Reason;
import io.github.felixsimbolon.rebut.inventory.InventoryProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.SavepointManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class Holds {

    private record Placed(Hold hold, Counter outcome) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Seats seats;
    private final Clock clock;
    private final InventoryProperties properties;
    private final Counter held;
    private final Counter rejected;
    private final Counter repeated;

    public Holds(JdbcClient jdbc, TransactionTemplate tx, Seats seats, Clock clock, InventoryProperties properties,
            MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.seats = seats;
        this.clock = clock;
        this.properties = properties;
        this.held = holdCounter(metrics, "held");
        this.rejected = holdCounter(metrics, "rejected");
        this.repeated = holdCounter(metrics, "repeat");
    }

    public boolean allowedQuantity(int quantity) {
        return quantity >= 1 && quantity <= properties.maxTicketsPerOrder();
    }

    public Hold hold(UUID orderId, UUID categoryId, int quantity) {
        return hold(orderId, categoryId, quantity, SeatChoice.BEST);
    }

    /**
     * Sets tickets or seats aside for an order, or records why that was not possible.
     * Calling it again for the same order returns the stored hold and changes nothing.
     */
    public Hold hold(UUID orderId, UUID categoryId, int quantity, SeatChoice choice) {
        if (!allowedQuantity(quantity)) {
            throw new IllegalArgumentException(
                    "Quantity must be between 1 and " + properties.maxTicketsPerOrder() + ", was " + quantity);
        }
        if (!choice.seatIds().isEmpty()
                && (choice.seatIds().size() != quantity || new HashSet<>(choice.seatIds()).size() != quantity)) {
            throw new IllegalArgumentException("Name " + quantity + " different seats, got " + choice.seatIds());
        }
        try {
            Placed placed = tx.execute(status -> holdInTransaction(orderId, categoryId, quantity, choice, status));
            placed.outcome().increment();
            return placed.hold();
        } catch (DataIntegrityViolationException e) {
            throw new IllegalArgumentException("Unknown ticket category " + categoryId, e);
        }
    }

    private Placed holdInTransaction(UUID orderId, UUID categoryId, int quantity, SeatChoice choice,
            SavepointManager savepoints) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(properties.holdDuration());

        // A concurrent duplicate blocks on the unique index here, then sees the first one's row.
        Optional<UUID> claimed = jdbc.sql("""
                        INSERT INTO hold (order_id, category_id, quantity, status, expires_at, created_at, updated_at)
                        VALUES (:orderId, :categoryId, :quantity, 'HELD', :expiresAt, :now, :now)
                        ON CONFLICT (order_id) DO NOTHING
                        RETURNING id
                        """)
                .param("orderId", orderId)
                .param("categoryId", categoryId)
                .param("quantity", quantity)
                .param("expiresAt", utc(expiresAt))
                .param("now", utc(now))
                .query(UUID.class)
                .optional();
        if (claimed.isEmpty()) {
            return new Placed(find(orderId).orElseThrow(), repeated);
        }

        boolean reserved = jdbc.sql("SELECT kind = 'RESERVED' FROM ticket_category WHERE id = :categoryId")
                .param("categoryId", categoryId)
                .query(Boolean.class)
                .single();
        Reason rejection;
        if (reserved) {
            rejection = choice.seatIds().isEmpty()
                    ? seats.takeBest(claimed.get(), categoryId, quantity, choice.together(), savepoints)
                    : seats.takeExact(claimed.get(), categoryId, choice.seatIds());
        } else if (!choice.seatIds().isEmpty()) {
            rejection = Reason.INVALID_SEATS;
        } else {
            rejection = takeFromCounter(categoryId, quantity) ? null : Reason.SOLD_OUT;
        }
        if (rejection == null) {
            List<String> labels = reserved ? seats.labelsOfOrder(orderId) : List.of();
            return new Placed(
                    new Hold(orderId, categoryId, quantity, HoldStatus.HELD, expiresAt, null, labels), held);
        }

        jdbc.sql("UPDATE hold SET status = 'REJECTED', expires_at = NULL, reason = :reason WHERE id = :id")
                .param("reason", rejection.name())
                .param("id", claimed.get())
                .update();
        return new Placed(
                new Hold(orderId, categoryId, quantity, HoldStatus.REJECTED, null, rejection, List.of()), rejected);
    }

    // The hot row goes last, so its lock is held only until the commit that follows.
    private boolean takeFromCounter(UUID categoryId, int quantity) {
        return jdbc.sql("""
                        UPDATE ticket_category SET available = available - :quantity
                        WHERE id = :categoryId AND available >= :quantity
                        """)
                .param("quantity", quantity)
                .param("categoryId", categoryId)
                .update() == 1;
    }

    private static Counter holdCounter(MeterRegistry metrics, String outcome) {
        return Counter.builder("inventory.holds")
                .description("Hold requests by outcome: held, rejected, or repeat of an earlier request")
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
        return tx.execute(status -> confirmInTransaction(orderId));
    }

    private ConfirmResult confirmInTransaction(UUID orderId) {
        Optional<UUID> confirmed = jdbc.sql("""
                        UPDATE hold SET status = 'CONFIRMED', updated_at = :now
                        WHERE order_id = :orderId AND status = 'HELD'
                        RETURNING id
                        """)
                .param("now", utc(clock.instant()))
                .param("orderId", orderId)
                .query(UUID.class)
                .optional();
        if (confirmed.isPresent()) {
            seats.sell(confirmed.get());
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
            record Released(UUID id, UUID categoryId, int quantity) {
            }
            Optional<Released> released = jdbc.sql("""
                            UPDATE hold SET status = 'RELEASED', updated_at = :now
                            WHERE order_id = :orderId AND status = 'HELD'
                            RETURNING id, category_id, quantity
                            """)
                    .param("now", utc(clock.instant()))
                    .param("orderId", orderId)
                    .query(Released.class)
                    .optional();
            if (released.isPresent()) {
                seats.free(List.of(released.get().id()));
                giveBack(released.get().categoryId(), released.get().quantity());
                return ReleaseResult.RELEASED;
            }
            return find(orderId)
                    .map(hold -> hold.status() == HoldStatus.CONFIRMED ? ReleaseResult.ALREADY_CONFIRMED : ReleaseResult.RELEASED)
                    .orElse(ReleaseResult.NOT_FOUND);
        });
    }

    /** Only a general category keeps a count; a reserved one gets its tickets back when the seats are freed. */
    void giveBack(UUID categoryId, int quantity) {
        jdbc.sql("""
                        UPDATE ticket_category SET available = available + :quantity
                        WHERE id = :categoryId AND kind = 'GENERAL'
                        """)
                .param("quantity", quantity)
                .param("categoryId", categoryId)
                .update();
    }

    public Optional<Hold> find(UUID orderId) {
        return jdbc.sql("""
                        SELECT order_id, category_id, quantity, status, expires_at, reason
                        FROM hold WHERE order_id = :orderId
                        """)
                .param("orderId", orderId)
                .query(Holds::mapHold)
                .optional()
                .map(this::withSeats);
    }

    // A second query, after the first has given its connection back. Only a live or sold hold has seats.
    private Hold withSeats(Hold hold) {
        if (hold.status() != HoldStatus.HELD && hold.status() != HoldStatus.CONFIRMED) {
            return hold;
        }
        return new Hold(hold.orderId(), hold.categoryId(), hold.quantity(), hold.status(), hold.expiresAt(), null,
                seats.labelsOfOrder(hold.orderId()));
    }

    private static Hold mapHold(ResultSet rs, int row) throws SQLException {
        OffsetDateTime expiresAt = rs.getObject("expires_at", OffsetDateTime.class);
        HoldStatus status = HoldStatus.valueOf(rs.getString("status"));
        // Holds rejected before reserved seating have no stored reason: they were all sold out.
        String reason = rs.getString("reason");
        Reason rejection = status != HoldStatus.REJECTED ? null : reason == null ? Reason.SOLD_OUT : Reason.valueOf(reason);
        return new Hold(
                rs.getObject("order_id", UUID.class),
                rs.getObject("category_id", UUID.class),
                rs.getInt("quantity"),
                status,
                expiresAt == null ? null : expiresAt.toInstant(),
                rejection,
                List.of());
    }

    static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
