package io.github.felixsimbolon.rebut.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends what is on the outbox to Kafka, and to RabbitMQ when the service has it, and marks it published
 * only after the broker acknowledges. If sending fails part way, the transaction rolls back and the
 * whole batch is sent again; receivers skip the repeats.
 */
public class OutboxPublisher {

    private record Row(long id, String topic, String key, String payload, String traceparent) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final KafkaTemplate<String, String> kafka;
    private final RabbitSender rabbit;
    private final int batchSize;
    private final Counter published;

    public OutboxPublisher(JdbcClient jdbc, TransactionTemplate tx, KafkaTemplate<String, String> kafka, int batchSize,
            MeterRegistry metrics) {
        this(jdbc, tx, kafka, null, batchSize, metrics);
    }

    /** @param rabbit null for a service without RabbitMQ; its outbox table then needs no destination column */
    public OutboxPublisher(JdbcClient jdbc, TransactionTemplate tx, KafkaTemplate<String, String> kafka,
            RabbitSender rabbit, int batchSize, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.kafka = kafka;
        this.rabbit = rabbit;
        this.batchSize = batchSize;
        this.published = Counter.builder("outbox.published")
                .description("Outbox messages acknowledged by the broker and marked published")
                .register(metrics);
    }

    /**
     * Publishes until a batch comes back short. Returns the number of messages sent. A broker that is down
     * only stalls its own rows: the other destination is still tried, then the first failure is rethrown.
     */
    public int publishAll() {
        int total = 0;
        RuntimeException failure = null;
        try {
            total += drain(this::publishBatch);
        } catch (RuntimeException e) {
            failure = e;
        }
        if (rabbit != null) {
            try {
                total += drain(this::publishRabbitBatch);
            } catch (RuntimeException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
        return total;
    }

    private int drain(IntSupplier batch) {
        int total = 0;
        int sent;
        do {
            sent = batch.getAsInt();
            total += sent;
        } while (sent == batchSize);
        return total;
    }

    public int publishBatch() {
        int sent = publishKafkaInTransaction();
        published.increment(sent);
        return sent;
    }

    /** Sends one batch of jobs for RabbitMQ. Throws, leaving the rows unsent, if the broker does not confirm all of them. */
    public int publishRabbitBatch() {
        if (rabbit == null) {
            throw new IllegalStateException("This service has no RabbitMQ sender");
        }
        int sent = publishRabbitInTransaction();
        published.increment(sent);
        return sent;
    }

    private int publishKafkaInTransaction() {
        return tx.execute(status -> {
            List<Row> rows = lock(rabbit == null ? "" : "AND destination = 'KAFKA'");
            if (rows.isEmpty()) {
                return 0;
            }

            List<CompletableFuture<?>> sends = new ArrayList<>();
            for (Row row : rows) {
                sends.add(kafka.send(kafkaRecord(row)));
            }
            try {
                CompletableFuture.allOf(sends.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException("Kafka did not acknowledge the outbox batch", e);
            }

            markPublished(rows);
            return rows.size();
        });
    }

    private int publishRabbitInTransaction() {
        return tx.execute(status -> {
            List<Row> rows = lock("AND destination = 'RABBIT'");
            if (rows.isEmpty()) {
                return 0;
            }
            rabbit.sendAll(rows.stream().map(row -> new RabbitSender.Job(row.topic(), row.payload(), row.traceparent())).toList());
            markPublished(rows);
            return rows.size();
        });
    }

    /** Locks the oldest unpublished rows so a second copy of the service skips them. */
    private List<Row> lock(String destinationFilter) {
        return jdbc.sql("""
                        SELECT id, topic, message_key, payload::text AS payload, traceparent FROM outbox
                        WHERE published_at IS NULL %s
                        ORDER BY id
                        LIMIT :batchSize
                        FOR UPDATE SKIP LOCKED
                        """.formatted(destinationFilter))
                .param("batchSize", batchSize)
                .query((rs, n) -> new Row(rs.getLong("id"), rs.getString("topic"), rs.getString("message_key"), rs.getString("payload"),
                        rs.getString("traceparent")))
                .list();
    }

    private static ProducerRecord<String, String> kafkaRecord(Row row) {
        return kafkaRecord(row.topic(), row.key(), row.payload(), row.traceparent());
    }

    /** Rows written before the traceparent column existed have none, and go without the header. */
    static ProducerRecord<String, String> kafkaRecord(String topic, String key, String payload, String traceparent) {
        var record = new ProducerRecord<String, String>(topic, key, payload);
        if (traceparent != null) {
            record.headers().add(Traces.HEADER, traceparent.getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }

    private void markPublished(List<Row> rows) {
        jdbc.sql("UPDATE outbox SET published_at = now() WHERE id IN (:ids)")
                .param("ids", rows.stream().map(Row::id).toList())
                .update();
    }
}
