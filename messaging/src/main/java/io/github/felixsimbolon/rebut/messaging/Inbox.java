package io.github.felixsimbolon.rebut.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The logbook of handled message ids. Kafka can deliver a message more than once;
 * recording the id in the same transaction as the work makes the second delivery a no-op.
 */
public class Inbox {

    private final JdbcClient jdbc;
    private final Counter duplicates;

    public Inbox(JdbcClient jdbc, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.duplicates = Counter.builder("inbox.duplicates")
                .description("Messages skipped because their id was already handled")
                .register(metrics);
    }

    /** True the first time this id is seen. Must run inside the transaction that does the work. */
    public boolean firstTime(UUID messageId) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Inbox.firstTime must run inside the transaction that does the work");
        }
        boolean first = jdbc.sql("INSERT INTO inbox (message_id) VALUES (:id) ON CONFLICT DO NOTHING")
                .param("id", messageId)
                .update() == 1;
        if (!first) {
            duplicates.increment();
        }
        return first;
    }
}
