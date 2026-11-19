package io.github.felixsimbolon.rebut.order.orders;

import io.github.felixsimbolon.rebut.contracts.Queues;
import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.HoldTickets;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.ChargePayment;
import io.github.felixsimbolon.rebut.messaging.Outbox;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The orders table. Every status change is one UPDATE guarded by the statuses it may start from,
 * so a late or repeated message cannot move an order backwards.
 */
@Service
public class Orders {

    /** The statuses the buyer is told about. */
    private static final Map<OrderStatus, NotificationJob.Kind> NOTIFIED = Map.of(
            OrderStatus.CONFIRMED, NotificationJob.Kind.CONFIRMED,
            OrderStatus.PAYMENT_FAILED, NotificationJob.Kind.PAYMENT_FAILED,
            OrderStatus.REFUNDED, NotificationJob.Kind.REFUNDED,
            OrderStatus.EXPIRED, NotificationJob.Kind.EXPIRED);

    /** @param created false when the buyer's Idempotency-Key had already created this order */
    public record Placed(Order order, boolean created) {
    }

    private static final String COLUMNS =
            "id, buyer_id, category_id, quantity, status, hold_expires_at, failure_reason, amount, payment_method";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Outbox outbox;
    private final Clock clock;
    private final Map<OrderStatus, Counter> transitions = new EnumMap<>(OrderStatus.class);

    public Orders(JdbcClient jdbc, TransactionTemplate tx, Outbox outbox, Clock clock, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.outbox = outbox;
        this.clock = clock;
        for (OrderStatus status : OrderStatus.values()) {
            transitions.put(status, Counter.builder("order.transitions")
                    .description("Orders that changed to a status, counted when the guarded update changed a row")
                    .tag("to", status.name())
                    .register(metrics));
        }
    }

    /**
     * Creates the order and queues the request to hold tickets, or returns the order this buyer
     * already created with the same Idempotency-Key.
     *
     * @throws IdempotencyKeyReusedException if that earlier order was for something else
     */
    public Order place(String buyerId, String idempotencyKey, UUID categoryId, int quantity) {
        return place(buyerId, idempotencyKey, categoryId, quantity, false).order();
    }

    /**
     * As above, and {@code tookStock} records that the stock gate took the order's tickets from the counter, so they are
     * added back if the order ends without them.
     */
    public Placed place(String buyerId, String idempotencyKey, UUID categoryId, int quantity, boolean tookStock) {
        return tx.execute(status -> {
            OffsetDateTime now = utc(clock.instant());
            // A concurrent duplicate blocks on the unique index here, then falls through to the first one's row.
            Optional<UUID> created = jdbc.sql("""
                            INSERT INTO orders (buyer_id, idempotency_key, category_id, quantity, status, took_stock, created_at, updated_at)
                            VALUES (:buyerId, :key, :categoryId, :quantity, 'PENDING', :tookStock, :now, :now)
                            ON CONFLICT (buyer_id, idempotency_key) DO NOTHING
                            RETURNING id
                            """)
                    .param("buyerId", buyerId)
                    .param("key", idempotencyKey)
                    .param("categoryId", categoryId)
                    .param("quantity", quantity)
                    .param("tookStock", tookStock)
                    .param("now", now)
                    .query(UUID.class)
                    .optional();
            if (created.isPresent()) {
                UUID orderId = created.get();
                transitions.get(OrderStatus.PENDING).increment();
                outbox.add(Topics.INVENTORY_COMMANDS, InventoryCommand.class,
                        new HoldTickets(UUID.randomUUID(), orderId, categoryId, quantity));
                return new Placed(
                        new Order(orderId, buyerId, categoryId, quantity, OrderStatus.PENDING, null, null, null, null), true);
            }

            Order existing = jdbc.sql("SELECT " + COLUMNS + " FROM orders WHERE buyer_id = :buyerId AND idempotency_key = :key")
                    .param("buyerId", buyerId)
                    .param("key", idempotencyKey)
                    .query(Orders::mapOrder)
                    .single();
            if (!existing.categoryId().equals(categoryId) || existing.quantity() != quantity) {
                throw new IdempotencyKeyReusedException(idempotencyKey);
            }
            return new Placed(existing, false);
        });
    }

    /**
     * Starts the payment of a held order. Asking again after it started returns the order as it is,
     * so a buyer's retry never charges twice.
     *
     * @return empty if the buyer has no such order
     * @throws NotPayableException if the order is not held and no payment was started
     */
    public Optional<Order> pay(UUID orderId, String buyerId, String paymentMethod) {
        return tx.execute(status -> {
            Optional<Order> found = find(orderId, buyerId);
            if (found.isEmpty() || found.get().paymentMethod() != null) {
                return found;
            }
            // A concurrent pay request waits on the row lock here, then sees PAYING and falls through.
            int started = jdbc.sql("""
                            UPDATE orders SET status = 'PAYING', payment_method = :method, updated_at = :now
                            WHERE id = :id AND status = 'HELD'
                            """)
                    .param("method", paymentMethod)
                    .param("now", utc(clock.instant()))
                    .param("id", orderId)
                    .update();
            Order order = find(orderId, buyerId).orElseThrow();
            if (started == 1) {
                transitions.get(OrderStatus.PAYING).increment();
                outbox.add(Topics.PAYMENT_COMMANDS, PaymentCommand.class, new ChargePayment(
                        UUID.randomUUID(), orderId, order.amount(), paymentMethod, order.holdExpiresAt()));
                return Optional.of(order);
            }
            if (order.paymentMethod() != null) {
                return Optional.of(order);
            }
            throw new NotPayableException(order.status());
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

    Optional<Order> find(UUID orderId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM orders WHERE id = :id")
                .param("id", orderId)
                .query(Orders::mapOrder)
                .optional();
    }

    boolean markHeld(UUID orderId, Instant expiresAt, long amount) {
        int updated = jdbc.sql("""
                        UPDATE orders SET status = 'HELD', hold_expires_at = :expiresAt, amount = :amount, updated_at = :now
                        WHERE id = :id AND status = 'PENDING'
                        """)
                .param("expiresAt", utc(expiresAt))
                .param("amount", amount)
                .param("now", utc(clock.instant()))
                .param("id", orderId)
                .update();
        return changed(OrderStatus.HELD, updated);
    }

    boolean markFailed(UUID orderId, String reason) {
        int updated = jdbc.sql("""
                        UPDATE orders SET status = 'FAILED', failure_reason = :reason, updated_at = :now
                        WHERE id = :id AND status = 'PENDING'
                        """)
                .param("reason", reason)
                .param("now", utc(clock.instant()))
                .param("id", orderId)
                .update();
        return changed(OrderStatus.FAILED, updated);
    }

    /**
     * Moves the order to {@code to} only if it is in one of {@code from}. When that changes a row and the
     * buyer is told about {@code to}, the notification job is queued in the same transaction, so a repeated
     * event, which changes no row, queues nothing.
     */
    boolean transition(UUID orderId, OrderStatus to, OrderStatus... from) {
        Optional<String> buyerId = jdbc.sql("""
                        UPDATE orders SET status = :to, updated_at = :now
                        WHERE id = :id AND status IN (:from)
                        RETURNING buyer_id
                        """)
                .param("to", to.name())
                .param("now", utc(clock.instant()))
                .param("id", orderId)
                .param("from", Arrays.stream(from).map(Enum::name).toList())
                .query(String.class)
                .optional();
        if (buyerId.isEmpty()) {
            return false;
        }
        changed(to, 1);
        NotificationJob.Kind kind = NOTIFIED.get(to);
        if (kind != null) {
            outbox.addJob(Queues.NOTIFICATION_JOBS,
                    new NotificationJob(UUID.randomUUID(), orderId, buyerId.get(), kind, clock.instant()));
        }
        return true;
    }

    private boolean changed(OrderStatus to, int rows) {
        if (rows != 1) {
            return false;
        }
        transitions.get(to).increment();
        return true;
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
                rs.getString("failure_reason"),
                rs.getObject("amount", Long.class),
                rs.getString("payment_method"));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
