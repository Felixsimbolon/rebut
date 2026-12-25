package io.github.felixsimbolon.rebut.identity.account;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/** The {@code attempt} table. */
@Repository
class JdbcAttemptLog implements AttemptLog {

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    JdbcAttemptLog(JdbcClient jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    @Override
    public List<Instant> since(String key, Instant since) {
        return jdbc.sql("SELECT made_at FROM attempt WHERE key = :key AND made_at >= :since ORDER BY made_at")
                .param("key", key)
                .param("since", utc(since))
                .query((rs, row) -> rs.getObject("made_at", OffsetDateTime.class).toInstant())
                .list();
    }

    @Override
    public void add(String key, Instant at) {
        jdbc.sql("INSERT INTO attempt (key, made_at) VALUES (:key, :at)")
                .param("key", key)
                .param("at", utc(at))
                .update();
    }

    @Override
    public void clear(String key) {
        jdbc.sql("DELETE FROM attempt WHERE key = :key").param("key", key).update();
    }

    /** An advisory lock on the key's hash, held to the end of the transaction. */
    @Override
    public <T> T alone(String key, Supplier<T> action) {
        return tx.execute(status -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
                    .param("key", key)
                    .query(rs -> { });
            return action.get();
        });
    }

    @Override
    public void forgetBefore(Instant before) {
        jdbc.sql("DELETE FROM attempt WHERE made_at < :before").param("before", utc(before)).update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
