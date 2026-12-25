package io.github.felixsimbolon.rebut.order.orders;

import io.github.felixsimbolon.rebut.contracts.Queues;
import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.HoldTickets;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.ReleaseHold;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.ChargePayment;
import io.github.felixsimbolon.rebut.messaging.Outbox;
import io.github.felixsimbolon.rebut.order.stock.StockGate;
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
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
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

    /** Statuses after which the tickets are on sale again, so an order that took them from the stock counter adds them back. */
    private static final Set<OrderStatus> GIVES_BACK = EnumSet.of(
            OrderStatus.SOLD_OUT, OrderStatus.FAILED, OrderStatus.EXPIRED, OrderStatus.PAYMENT_FAILED,
            OrderStatus.CANCELLED);

    /** What a status change returns about the row it changed. */
    private record Changed(String buyerId, UUID categoryId, int quantity, boolean tookStock, String email) {
    }

    /** @param created false when the buyer's Idempotency-Key had already created this order */
    public record Placed(Order order, boolean created) {
    }

    private static final Logger log = LoggerFactory.getLogger(Orders.class);

    private static final int CODE_ATTEMPTS = 5;

    private static final String COLUMNS =
            "id, buyer_id, category_id, quantity, status, hold_expires_at, failure_reason, amount, payment_method, "
                    + "payment_code, payment_expires_at, payment_idempotency_key, seats";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Outbox outbox;
    private final Clock clock;
    private final StockGate stockGate;
    private final PaymentCodes codes;
    private final StatusPublisher publisher;
    /** A unique violation aborts a Postgres transaction, so a code that collides is retried inside a savepoint. */
    private final TransactionTemplate savepoint;
    private final Map<OrderStatus, Counter> transitions = new EnumMap<>(OrderStatus.class);

    public Orders(JdbcClient jdbc, TransactionTemplate tx, Outbox outbox, Clock clock, StockGate stockGate,
            PaymentCodes codes, StatusPublisher publisher, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.outbox = outbox;
        this.clock = clock;
        this.stockGate = stockGate;
        this.codes = codes;
        this.publisher = publisher;
        this.savepoint = new TransactionTemplate(tx.getTransactionManager());
        this.savepoint.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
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
     * {@code tookStock} records that the stock gate took the order's tickets from the counter, so they are added back
     * if the order ends without them.
     *
     * {@code email} is kept only when this call creates the order; a retry with the same key and another address keeps the first.
     * {@code seats} is what the buyer asked for in a reserved category, {@link SeatRequest#NONE} otherwise.
     *
     * @throws IdempotencyKeyReusedException if that earlier order was for something else
     */
    public Placed place(String buyerId, String idempotencyKey, UUID categoryId, int quantity, boolean tookStock,
            String email, SeatRequest seats) {
        return tx.execute(status -> {
            OffsetDateTime now = utc(clock.instant());
            // A concurrent duplicate blocks on the unique index here, then falls through to the first one's row.
            Optional<UUID> created = jdbc.sql("""
                            INSERT INTO orders (buyer_id, idempotency_key, category_id, quantity, status, took_stock, email,
                                seat_choice, created_at, updated_at)
                            VALUES (:buyerId, :key, :categoryId, :quantity, 'PENDING', :tookStock, :email, :seatChoice,
                                :now, :now)
                            ON CONFLICT (buyer_id, idempotency_key) DO NOTHING
                            RETURNING id
                            """)
                    .param("buyerId", buyerId)
                    .param("key", idempotencyKey)
                    .param("categoryId", categoryId)
                    .param("quantity", quantity)
                    .param("tookStock", tookStock)
                    .param("email", email, Types.VARCHAR)
                    .param("seatChoice", seats.stored(), Types.VARCHAR)
                    .param("now", now)
                    .query(UUID.class)
                    .optional();
            if (created.isPresent()) {
                UUID orderId = created.get();
                transitions.get(OrderStatus.PENDING).increment();
                outbox.add(Topics.INVENTORY_COMMANDS, InventoryCommand.class,
                        new HoldTickets(UUID.randomUUID(), orderId, categoryId, quantity, seats.seatIds(),
                                seats.together()));
                return new Placed(
                        new Order(orderId, buyerId, categoryId, quantity, OrderStatus.PENDING, null, null, null, null, null,
                                null, null, List.of()), true);
            }

            Order existing = jdbc.sql("SELECT " + COLUMNS + " FROM orders WHERE buyer_id = :buyerId AND idempotency_key = :key")
                    .param("buyerId", buyerId)
                    .param("key", idempotencyKey)
                    .query(Orders::mapOrder)
                    .single();
            String choice = jdbc.sql("SELECT seat_choice FROM orders WHERE id = :id")
                    .param("id", existing.id())
                    .query((rs, row) -> Optional.ofNullable(rs.getString(1)))
                    .single()
                    .orElse(null);
            if (!existing.categoryId().equals(categoryId) || existing.quantity() != quantity
                    || !Objects.equals(choice, seats.stored())) {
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
        return tx.execute(status -> startPayment(find(orderId, buyerId), paymentMethod, null, false));
    }

    /**
     * Pays the order that holds this code. The same guarded update as {@link #pay}, with the deadline in its condition,
     * so a code past its deadline is refused here and no ChargePayment is queued for the bank.
     *
     * A repeat with the key that started the payment gets the order as it is, like a repeat of pay. Any other key
     * on an order that is already paid, cancelled or expired is refused.
     *
     * @return empty if no order has this code
     * @throws PaymentCodeRefusedException if the code cannot start a payment now
     */
    public Optional<Order> payByCode(String code, String idempotencyKey, String paymentMethod) {
        return tx.execute(status -> {
            Optional<Order> started;
            try {
                started = startPayment(findByCode(code), paymentMethod, idempotencyKey, true);
            } catch (NotPayableException e) {
                throw new PaymentCodeRefusedException(e.status());
            }
            if (started.isPresent() && !idempotencyKey.equals(started.get().paymentKey())) {
                throw new PaymentCodeRefusedException(started.get().status());
            }
            return started;
        });
    }

    /** The one place a payment starts, shared by pay by order id and by code; both race on the same row guard. */
    private Optional<Order> startPayment(Optional<Order> found, String paymentMethod, String idempotencyKey,
            boolean beforeDeadline) {
        if (found.isEmpty() || found.get().paymentMethod() != null) {
            return found;
        }
        UUID orderId = found.get().id();
        // A concurrent pay request waits on the row lock here, then sees PAYING and falls through.
        int started = jdbc.sql("""
                        UPDATE orders SET status = 'PAYING', payment_method = :method, payment_idempotency_key = :key, updated_at = :now
                        WHERE id = :id AND status = 'HELD'
                        """ + (beforeDeadline ? "AND payment_expires_at > :now" : ""))
                .param("method", paymentMethod)
                .param("key", idempotencyKey, Types.VARCHAR)
                .param("now", utc(clock.instant()))
                .param("id", orderId)
                .update();
        Order order = find(orderId).orElseThrow();
        if (started == 1) {
            changed(orderId, OrderStatus.PAYING, 1);
            outbox.add(Topics.PAYMENT_COMMANDS, PaymentCommand.class, new ChargePayment(
                    UUID.randomUUID(), orderId, order.amount(), paymentMethod, order.holdExpiresAt()));
            return Optional.of(order);
        }
        if (order.paymentMethod() != null) {
            return Optional.of(order);
        }
        throw new NotPayableException(order.status());
    }

    /**
     * Gives up a held order. The one UPDATE that moves HELD to CANCELLED and the one that moves HELD to PAYING exclude
     * each other on the row, so a cancel and a pay racing for the same order cannot both win. The release is queued in
     * the same transaction, so a cancelled order always frees its tickets.
     *
     * @return empty if the buyer has no such order
     * @throws NotCancellableException if the order is not held
     */
    public Optional<Order> cancel(UUID orderId, String buyerId) {
        return tx.execute(status -> {
            Optional<Changed> row = jdbc.sql("""
                            UPDATE orders SET status = 'CANCELLED', updated_at = :now
                            WHERE id = :id AND buyer_id = :buyerId AND status = 'HELD'
                            RETURNING buyer_id, category_id, quantity, took_stock, email
                            """)
                    .param("now", utc(clock.instant()))
                    .param("id", orderId)
                    .param("buyerId", buyerId)
                    .query(Orders::mapChanged)
                    .optional();
            if (row.isEmpty()) {
                Optional<Order> current = find(orderId, buyerId);
                if (current.isPresent()) {
                    throw new NotCancellableException(current.get().status());
                }
                return current;
            }
            changed(orderId, OrderStatus.CANCELLED, 1);
            giveBackAfterCommit(OrderStatus.CANCELLED, row.get());
            outbox.add(Topics.INVENTORY_COMMANDS, InventoryCommand.class, new ReleaseHold(UUID.randomUUID(), orderId));
            return find(orderId, buyerId);
        });
    }

    /** The buyer's newest orders first, at most {@code limit}. */
    public List<Order> recent(String buyerId, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM orders WHERE buyer_id = :buyerId ORDER BY created_at DESC, id DESC LIMIT :limit")
                .param("buyerId", buyerId)
                .param("limit", limit)
                .query(Orders::mapOrder)
                .list();
    }

    /** Only the buyer who placed the order can see it. */
    public Optional<Order> find(UUID orderId, String buyerId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM orders WHERE id = :id AND buyer_id = :buyerId")
                .param("id", orderId)
                .param("buyerId", buyerId)
                .query(Orders::mapOrder)
                .optional();
    }

    /** The code alone identifies the order, so the buyer is not checked; a malformed code finds nothing. */
    Optional<Order> findByCode(String code) {
        if (!PaymentCodes.wellFormed(code)) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT " + COLUMNS + " FROM orders WHERE payment_code = :code")
                .param("code", code)
                .query(Orders::mapOrder)
                .optional();
    }

    /** Whether a pay by code would be accepted now; the guarded update still decides when it comes to it. */
    boolean payableByCode(Order order) {
        return order.status() == OrderStatus.HELD && order.paymentMethod() == null
                && order.paymentExpiresAt() != null && clock.instant().isBefore(order.paymentExpiresAt());
    }

    Optional<Order> find(UUID orderId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM orders WHERE id = :id")
                .param("id", orderId)
                .query(Orders::mapOrder)
                .optional();
    }

    /** The hold's expiry is also the payment deadline, and the code is assigned in the same UPDATE that holds the order. */
    boolean markHeld(UUID orderId, Instant expiresAt, long amount, List<String> seats, UUID eventId) {
        for (int attempt = 0; attempt < CODE_ATTEMPTS; attempt++) {
            String code = codes.next();
            try {
                Integer updated = savepoint.execute(status -> jdbc.sql("""
                                UPDATE orders SET status = 'HELD', hold_expires_at = :expiresAt, amount = :amount,
                                    payment_code = :code, payment_expires_at = :expiresAt, seats = :seats,
                                    event_id = :eventId, updated_at = :now
                                WHERE id = :id AND status = 'PENDING'
                                """)
                        .param("expiresAt", utc(expiresAt))
                        .param("amount", amount)
                        .param("seats", seats.isEmpty() ? null : String.join("\n", seats), Types.VARCHAR)
                        .param("eventId", eventId, Types.OTHER)
                        .param("code", code)
                        .param("now", utc(clock.instant()))
                        .param("id", orderId)
                        .update());
                return changed(orderId, OrderStatus.HELD, updated);
            } catch (DuplicateKeyException collision) {
                log.warn("Payment code collided for order {}, drawing another", orderId);
            }
        }
        throw new IllegalStateException("No free payment code after " + CODE_ATTEMPTS + " draws for order " + orderId);
    }

    boolean markFailed(UUID orderId, String reason) {
        Optional<Changed> failed = jdbc.sql("""
                        UPDATE orders SET status = 'FAILED', failure_reason = :reason, updated_at = :now
                        WHERE id = :id AND status = 'PENDING'
                        RETURNING buyer_id, category_id, quantity, took_stock, email
                        """)
                .param("reason", reason)
                .param("now", utc(clock.instant()))
                .param("id", orderId)
                .query(Orders::mapChanged)
                .optional();
        if (failed.isEmpty()) {
            return false;
        }
        changed(orderId, OrderStatus.FAILED, 1);
        giveBackAfterCommit(OrderStatus.FAILED, failed.get());
        return true;
    }

    /**
     * Moves the order to {@code to} only if it is in one of {@code from}. When that changes a row and the
     * buyer is told about {@code to}, the notification job is queued in the same transaction, so a repeated
     * event, which changes no row, queues nothing.
     */
    boolean transition(UUID orderId, OrderStatus to, OrderStatus... from) {
        Optional<Changed> row = jdbc.sql("""
                        UPDATE orders SET status = :to, updated_at = :now
                        WHERE id = :id AND status IN (:from)
                        RETURNING buyer_id, category_id, quantity, took_stock, email
                        """)
                .param("to", to.name())
                .param("now", utc(clock.instant()))
                .param("id", orderId)
                .param("from", Arrays.stream(from).map(Enum::name).toList())
                .query(Orders::mapChanged)
                .optional();
        if (row.isEmpty()) {
            return false;
        }
        changed(orderId, to, 1);
        giveBackAfterCommit(to, row.get());
        NotificationJob.Kind kind = NOTIFIED.get(to);
        if (kind != null) {
            outbox.addJob(Queues.NOTIFICATION_JOBS,
                    new NotificationJob(UUID.randomUUID(), orderId, row.get().buyerId(), kind, clock.instant(),
                            row.get().categoryId(), row.get().quantity(), row.get().email()));
        }
        return true;
    }

    /**
     * Tickets of orders still PENDING that were taken from the stock counter. Inventory has not counted them yet,
     * so the reconciliation subtracts them from what Inventory reports.
     */
    public long pendingStockTaken(UUID categoryId) {
        return jdbc.sql("""
                        SELECT COALESCE(SUM(quantity), 0) FROM orders
                        WHERE category_id = :categoryId AND status = 'PENDING' AND took_stock
                        """)
                .param("categoryId", categoryId)
                .query(Long.class)
                .single();
    }

    static boolean givesBack(OrderStatus to, boolean tookStock) {
        return tookStock && GIVES_BACK.contains(to);
    }

    /** After the commit, so a rolled back change never gives tickets back; a crash in between leaves the counter low for the reconciliation. */
    private void giveBackAfterCommit(OrderStatus to, Changed row) {
        if (!givesBack(to, row.tookStock())) {
            return;
        }
        Runnable giveBack = () -> stockGate.giveBack(row.categoryId(), row.quantity());
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            giveBack.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                giveBack.run();
            }
        });
    }

    /** Every change of an existing order's status goes through here, so it is counted and published once. */
    private boolean changed(UUID orderId, OrderStatus to, int rows) {
        if (rows != 1) {
            return false;
        }
        transitions.get(to).increment();
        publisher.afterCommit(orderId, to);
        return true;
    }

    private static Changed mapChanged(ResultSet rs, int row) throws SQLException {
        return new Changed(rs.getString("buyer_id"), rs.getObject("category_id", UUID.class), rs.getInt("quantity"),
                rs.getBoolean("took_stock"), rs.getString("email"));
    }

    private static Order mapOrder(ResultSet rs, int row) throws SQLException {
        OffsetDateTime holdExpiresAt = rs.getObject("hold_expires_at", OffsetDateTime.class);
        OffsetDateTime paymentExpiresAt = rs.getObject("payment_expires_at", OffsetDateTime.class);
        return new Order(
                rs.getObject("id", UUID.class),
                rs.getString("buyer_id"),
                rs.getObject("category_id", UUID.class),
                rs.getInt("quantity"),
                OrderStatus.valueOf(rs.getString("status")),
                holdExpiresAt == null ? null : holdExpiresAt.toInstant(),
                rs.getString("failure_reason"),
                rs.getObject("amount", Long.class),
                rs.getString("payment_method"),
                rs.getString("payment_code"),
                paymentExpiresAt == null ? null : paymentExpiresAt.toInstant(),
                rs.getString("payment_idempotency_key"),
                seatLabels(rs.getString("seats")));
    }

    private static List<String> seatLabels(String stored) {
        return stored == null ? List.of() : List.of(stored.split("\n"));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
