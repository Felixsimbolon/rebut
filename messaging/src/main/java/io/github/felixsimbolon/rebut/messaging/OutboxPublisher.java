package io.github.felixsimbolon.rebut.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends what is on the outbox to Kafka and marks it published. If sending fails part way,
 * the transaction rolls back and the whole batch is sent again; receivers skip the repeats.
 */
public class OutboxPublisher {

    private record Row(long id, String topic, String key, String payload) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final KafkaTemplate<String, String> kafka;
    private final int batchSize;
    private final Counter published;

    public OutboxPublisher(JdbcClient jdbc, TransactionTemplate tx, KafkaTemplate<String, String> kafka, int batchSize,
            MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.kafka = kafka;
        this.batchSize = batchSize;
        this.published = Counter.builder("outbox.published")
                .description("Outbox messages acknowledged by Kafka and marked published")
                .register(metrics);
    }

    /** Publishes until a batch comes back short. Returns the number of messages sent. */
    public int publishAll() {
        int total = 0;
        int sent;
        do {
            sent = publishBatch();
            total += sent;
        } while (sent == batchSize);
        return total;
    }

    public int publishBatch() {
        int sent = publishInTransaction();
        published.increment(sent);
        return sent;
    }

    private int publishInTransaction() {
        return tx.execute(status -> {
            List<Row> rows = jdbc.sql("""
                            SELECT id, topic, message_key, payload::text AS payload FROM outbox
                            WHERE published_at IS NULL
                            ORDER BY id
                            LIMIT :batchSize
                            FOR UPDATE SKIP LOCKED
                            """)
                    .param("batchSize", batchSize)
                    .query((rs, n) -> new Row(rs.getLong("id"), rs.getString("topic"), rs.getString("message_key"), rs.getString("payload")))
                    .list();
            if (rows.isEmpty()) {
                return 0;
            }

            List<CompletableFuture<?>> sends = new ArrayList<>();
            for (Row row : rows) {
                sends.add(kafka.send(row.topic(), row.key(), row.payload()));
            }
            try {
                CompletableFuture.allOf(sends.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException("Kafka did not acknowledge the outbox batch", e);
            }

            jdbc.sql("UPDATE outbox SET published_at = now() WHERE id IN (:ids)")
                    .param("ids", rows.stream().map(Row::id).toList())
                    .update();
            return rows.size();
        });
    }
}
