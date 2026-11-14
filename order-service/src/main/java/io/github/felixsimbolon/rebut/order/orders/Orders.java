package io.github.felixsimbolon.rebut.order.orders;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.HoldTickets;
import io.github.felixsimbolon.rebut.messaging.Outbox;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class Orders {

    private static final String COLUMNS =
            "id, buyer_id, category_id, quantity, status, hold_expires_at, failure_reason";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Outbox outbox;
    private final Clock clock;

    public Orders(JdbcClient jdbc, TransactionTemplate tx, Outbox outbox, Clock clock) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.outbox = outbox;
        this.clock = clock;
    }

    /**
     * Creates the order and queues the request to hold tickets, or returns the order this buyer
     * already created with the same Idempotency-Key.
     *
     * @throws IdempotencyKeyReusedException if that earlier order was for something else
     */
    public Order place(String buyerId, String idempotencyKey, UUID categoryId, int quantity) {
        return tx.execute(status -> {
            OffsetDateTime now = utc(clock.instant());
            // A concurrent duplicate blocks on the unique index here, then falls through to the first one's row.
            Optional<UUID> created = jdbc.sql("""
                            INSERT INTO orders (buyer_id, idempotency_key, category_id, quantity, status, created_at, updated_at)
                            VALUES (:buyerId, :key, :categoryId, :quantity, 'PENDING', :now, :now)
                            ON CONFLICT (buyer_id, idempotency_key) DO NOTHING
                            RETURNING id
                            """)
                    .param("buyerId", buyerId)
                    .param("key", idempotencyKey)
                    .param("categoryId", categoryId)
                    .param("quantity", quantity)
                    .param("now", now)
                    .query(UUID.class)
                    .optional();
            if (created.isPresent()) {
                UUID orderId = created.get();
                outbox.add(Topics.INVENTORY_COMMANDS, InventoryCommand.class,
                        new HoldTickets(UUID.randomUUID(), orderId, categoryId, quantity));
                return new Order(orderId, buyerId, categoryId, quantity, OrderStatus.PENDING, null, null);
            }

            Order existing = jdbc.sql("SELECT " + COLUMNS + " FROM orders WHERE buyer_id = :buyerId AND idempotency_key = :key")
                    .param("buyerId", buyerId)
                    .param("key", idempotencyKey)
                    .query(Orders::mapOrder)
                    .single();
            if (!existing.categoryId().equals(categoryId) || existing.quantity() != quantity) {
                throw new IdempotencyKeyReusedException(idempotencyKey);
            }
            return existing;
        });
    }

    /** Only the buyer who placed the order can see it. */
    public Optional<Order> find(UUID orderId, String buyerId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM orders WHERE id = :id AND buyer_id = :buyerId")
                .param("id", orderId)
                .param("buyerId", buyerId)
                .query(Orders::mapOrder)
                .optional();
    }

    /** Each transition below fires only from the status it expects, and returns whether it did. */
    public boolean markHeld(UUID orderId, Instant expiresAt) {
        return jdbc.sql("""
                        UPDATE orders SET status = 'HELD', hold_expires_at = :expiresAt, updated_at = :now
                        WHERE id = :id AND status = 'PENDING'
                        """)
                .param("expiresAt", utc(expiresAt))
                .param("now", utc(clock.instant()))
                .param("id", orderId)
                .update() == 1;
    }

    public boolean markSoldOut(UUID orderId) {
        return jdbc.sql("UPDATE orders SET status = 'SOLD_OUT', updated_at = :now WHERE id = :id AND status = 'PENDING'")
                .param("now", utc(clock.instant()))
                .param("id", orderId)
                .update() == 1;
    }

    public boolean markFailed(UUID orderId, String reason) {
        return jdbc.sql("""
                        UPDATE orders SET status = 'FAILED', failure_reason = :reason, updated_at = :now
                        WHERE id = :id AND status = 'PENDING'
                        """)
                .param("reason", reason)
                .param("now", utc(clock.instant()))
                .param("id", orderId)
                .update() == 1;
    }

    /** Also from PENDING, so an expiry that overtakes its TicketsHeld cannot leave the order HELD forever. */
    public boolean markExpired(UUID orderId) {
        return jdbc.sql("UPDATE orders SET status = 'EXPIRED', updated_at = :now WHERE id = :id AND status IN ('PENDING', 'HELD')")
                .param("now", utc(clock.instant()))
                .param("id", orderId)
                .update() == 1;
    }

    private static Order mapOrder(ResultSet rs, int row) throws SQLException {
        OffsetDateTime holdExpiresAt = rs.getObject("hold_expires_at", OffsetDateTime.class);
        return new Order(
                rs.getObject("id", UUID.class),
                rs.getString("buyer_id"),
                rs.getObject("category_id", UUID.class),
                rs.getInt("quantity"),
                OrderStatus.valueOf(rs.getString("status")),
                holdExpiresAt == null ? null : holdExpiresAt.toInstant(),
                rs.getString("failure_reason"));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
