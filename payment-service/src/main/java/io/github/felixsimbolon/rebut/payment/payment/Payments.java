package io.github.felixsimbolon.rebut.payment.payment;

import io.github.felixsimbolon.rebut.contracts.payment.Purpose;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The payments table, one row per order or per resale purchase (the order_id column holds either id).
 * Every change of status names the status it expects to leave, and reports whether it did.
 * Two things racing for the same payment cannot both win, and the loser skips its outbox message.
 * Callers run these inside their own transaction.
 */
@Repository
public class Payments {

    private static final String COLUMNS = """
            order_id, amount, payment_method, hold_expires_at, status, failure_reason,
            first_unknown_at, refund_started_at, next_attempt_at, updated_at, purpose
            """;

    private final JdbcClient jdbc;

    Payments(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Payment> find(UUID orderId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payments WHERE order_id = :orderId")
                .param("orderId", orderId)
                .query(Payments::map)
                .optional();
    }

    /** False if the order already has a payment: one payment per order, whatever messages arrive. */
    boolean create(UUID orderId, long amount, String paymentMethod, Instant holdExpiresAt, PaymentStatus status,
            String failureReason, Purpose purpose, Instant now) {
        return jdbc.sql("""
                        INSERT INTO payments (order_id, amount, payment_method, hold_expires_at, status, failure_reason,
                                              purpose, created_at, updated_at)
                        VALUES (:orderId, :amount, :method, :holdExpiresAt, :status, :failureReason, :purpose, :now, :now)
                        ON CONFLICT (order_id) DO NOTHING
                        """)
                .param("orderId", orderId)
                .param("amount", amount)
                .param("method", paymentMethod)
                .param("holdExpiresAt", utc(holdExpiresAt))
                .param("status", status.name())
                .param("failureReason", failureReason)
                .param("purpose", purpose.name())
                .param("now", utc(now))
                .update() == 1;
    }

    /** Moves to a final status for a charge. No job is due any more. Empty if the payment was not in {@code from}. */
    Optional<Purpose> settle(UUID orderId, PaymentStatus from, PaymentStatus to, String failureReason, Instant now) {
        return jdbc.sql("""
                        UPDATE payments SET status = :to, failure_reason = :failureReason, next_attempt_at = NULL, updated_at = :now
                        WHERE order_id = :orderId AND status = :from
                        RETURNING purpose
                        """)
                .param("orderId", orderId)
                .param("from", from.name())
                .param("to", to.name())
                .param("failureReason", failureReason)
                .param("now", utc(now))
                .query(Purpose.class)
                .optional();
    }

    /** CHARGING to UNKNOWN. The first re-check is due at nextAttemptAt. */
    Optional<Purpose> markUnknown(UUID orderId, Instant now, Instant nextAttemptAt) {
        return jdbc.sql("""
                        UPDATE payments SET status = 'UNKNOWN', first_unknown_at = :now, next_attempt_at = :next, updated_at = :now
                        WHERE order_id = :orderId AND status = 'CHARGING'
                        RETURNING purpose
                        """)
                .param("orderId", orderId)
                .param("now", utc(now))
                .param("next", utc(nextAttemptAt))
                .query(Purpose.class)
                .optional();
    }

    /** CHARGING to CHARGE_DEFERRED, after the circuit breaker refused the charge. The retry is due at nextAttemptAt. */
    boolean deferCharge(UUID orderId, Instant now, Instant nextAttemptAt) {
        return jdbc.sql("""
                        UPDATE payments SET status = 'CHARGE_DEFERRED', next_attempt_at = :next, updated_at = :now
                        WHERE order_id = :orderId AND status = 'CHARGING'
                        """)
                .param("orderId", orderId)
                .param("now", utc(now))
                .param("next", utc(nextAttemptAt))
                .update() == 1;
    }

    /** CHARGE_DEFERRED back to CHARGING for the retry. Only one delivery of a repeated job can win this. */
    boolean resumeCharge(UUID orderId, Instant now) {
        return jdbc.sql("""
                        UPDATE payments SET status = 'CHARGING', next_attempt_at = NULL, updated_at = :now
                        WHERE order_id = :orderId AND status = 'CHARGE_DEFERRED'
                        """)
                .param("orderId", orderId)
                .param("now", utc(now))
                .update() == 1;
    }

    /** SUCCEEDED to REFUND_PENDING. The first refund retry is due at nextAttemptAt, in case the first try fails. */
    boolean startRefund(UUID orderId, Instant now, Instant nextAttemptAt) {
        return jdbc.sql("""
                        UPDATE payments SET status = 'REFUND_PENDING', refund_started_at = :now, next_attempt_at = :next, updated_at = :now
                        WHERE order_id = :orderId AND status = 'SUCCEEDED'
                        """)
                .param("orderId", orderId)
                .param("now", utc(now))
                .param("next", utc(nextAttemptAt))
                .update() == 1;
    }

    /** Records when the next job for an unsettled payment is due. Null means none is, which hides it from the safety net. */
    boolean setNextAttempt(UUID orderId, PaymentStatus whileIn, Instant nextAttemptAt) {
        return jdbc.sql("UPDATE payments SET next_attempt_at = :next WHERE order_id = :orderId AND status = :status")
                .param("orderId", orderId)
                .param("status", whileIn.name())
                .param("next", nextAttemptAt == null ? null : utc(nextAttemptAt))
                .update() == 1;
    }

    /** Payments in CHARGING since before the cutoff, locked for this transaction and skipped if another instance has them. */
    List<UUID> lockStuckCharging(Instant cutoff, int limit) {
        return jdbc.sql("""
                        SELECT order_id FROM payments
                        WHERE status = 'CHARGING' AND updated_at < :cutoff
                        ORDER BY updated_at LIMIT :limit
                        FOR UPDATE SKIP LOCKED
                        """)
                .param("cutoff", utc(cutoff))
                .param("limit", limit)
                .query((rs, row) -> rs.getObject("order_id", UUID.class))
                .list();
    }

    record LostJob(UUID orderId, PaymentStatus status, Instant holdExpiresAt) {
    }

    /** Unsettled payments whose next job was due before the cutoff and never ran. */
    List<LostJob> lockLostJobs(Instant cutoff, int limit) {
        return jdbc.sql("""
                        SELECT order_id, status, hold_expires_at FROM payments
                        WHERE status IN ('CHARGE_DEFERRED', 'UNKNOWN', 'REFUND_PENDING') AND next_attempt_at < :cutoff
                        ORDER BY next_attempt_at LIMIT :limit
                        FOR UPDATE SKIP LOCKED
                        """)
                .param("cutoff", utc(cutoff))
                .param("limit", limit)
                .query((rs, row) -> new LostJob(rs.getObject("order_id", UUID.class), PaymentStatus.valueOf(rs.getString("status")),
                        instant(rs, "hold_expires_at")))
                .list();
    }

    private static Payment map(ResultSet rs, int row) throws SQLException {
        return new Payment(
                rs.getObject("order_id", UUID.class),
                rs.getLong("amount"),
                rs.getString("payment_method"),
                instant(rs, "hold_expires_at"),
                PaymentStatus.valueOf(rs.getString("status")),
                rs.getString("failure_reason"),
                instant(rs, "first_unknown_at"),
                instant(rs, "refund_started_at"),
                instant(rs, "next_attempt_at"),
                instant(rs, "updated_at"),
                Purpose.valueOf(rs.getString("purpose")));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
