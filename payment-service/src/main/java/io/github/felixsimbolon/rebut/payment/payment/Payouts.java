package io.github.felixsimbolon.rebut.payment.payment;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The payouts table. The primary key is the resale purchase, so a resale is owed once, whatever messages arrive. */
@Repository
public class Payouts {

    /** next attempt null on a PENDING row means the retries gave up and a person has to look. */
    public record Payout(UUID referenceId, String payee, long amount, String status, Instant createdAt) {
    }

    static final String PENDING = "PENDING";

    private final JdbcClient jdbc;

    Payouts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Payout> find(UUID referenceId) {
        return jdbc.sql("SELECT reference_id, payee, amount, status, created_at FROM payouts WHERE reference_id = :id")
                .param("id", referenceId)
                .query((rs, row) -> new Payout(rs.getObject("reference_id", UUID.class), rs.getString("payee"),
                        rs.getLong("amount"), rs.getString("status"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .optional();
    }

    /** False if the resale already has a payout. */
    boolean create(UUID referenceId, String payee, long amount, Instant now, Instant nextAttemptAt) {
        return jdbc.sql("""
                        INSERT INTO payouts (reference_id, payee, amount, status, next_attempt_at, created_at, updated_at)
                        VALUES (:id, :payee, :amount, 'PENDING', :next, :now, :now)
                        ON CONFLICT (reference_id) DO NOTHING
                        """)
                .param("id", referenceId)
                .param("payee", payee)
                .param("amount", amount)
                .param("next", utc(nextAttemptAt))
                .param("now", utc(now))
                .update() == 1;
    }

    boolean markPaid(UUID referenceId, Instant now) {
        return jdbc.sql("""
                        UPDATE payouts SET status = 'PAID', next_attempt_at = NULL, updated_at = :now
                        WHERE reference_id = :id AND status = 'PENDING'
                        """)
                .param("id", referenceId)
                .param("now", utc(now))
                .update() == 1;
    }

    boolean setNextAttempt(UUID referenceId, Instant nextAttemptAt) {
        return jdbc.sql("UPDATE payouts SET next_attempt_at = :next WHERE reference_id = :id AND status = 'PENDING'")
                .param("id", referenceId)
                .param("next", nextAttemptAt == null ? null : utc(nextAttemptAt))
                .update() == 1;
    }

    /** Unpaid payouts whose next job was due before the cutoff and never ran. */
    List<UUID> lockLostJobs(Instant cutoff, int limit) {
        return jdbc.sql("""
                        SELECT reference_id FROM payouts
                        WHERE status = 'PENDING' AND next_attempt_at < :cutoff
                        ORDER BY next_attempt_at LIMIT :limit
                        FOR UPDATE SKIP LOCKED
                        """)
                .param("cutoff", utc(cutoff))
                .param("limit", limit)
                .query((rs, row) -> rs.getObject("reference_id", UUID.class))
                .list();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
