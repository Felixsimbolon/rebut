package io.github.felixsimbolon.rebut.messaging;

import io.github.felixsimbolon.rebut.contracts.Message;
import java.sql.Types;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * The "to send" list. A message added here is saved in the same transaction as the change
 * that caused it, so either both happen or neither does. OutboxPublisher sends it later. The row also keeps the
 * traceparent of the span that wrote it, so the trace can go on after the relay.
 */
public class Outbox {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Traces traces;

    public Outbox(JdbcClient jdbc, JsonMapper json) {
        this(jdbc, json, Traces.disabled());
    }

    public Outbox(JdbcClient jdbc, JsonMapper json, Traces traces) {
        this.jdbc = jdbc;
        this.json = json;
        this.traces = traces;
    }

    /**
     * @param type the sealed interface the receiver reads the message as, so the JSON carries its "type" field
     */
    public <T extends Message> void add(String topic, Class<T> type, T message) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Outbox.add must run inside the transaction that makes the change");
        }
        jdbc.sql("""
                        INSERT INTO outbox (topic, message_key, payload, traceparent)
                        VALUES (:topic, :key, :payload::jsonb, :traceparent)
                        """)
                .param("topic", topic)
                .param("key", message.orderId().toString())
                .param("payload", json.writerFor(type).writeValueAsString(message))
                .param("traceparent", traces.current(), Types.VARCHAR)
                .update();
    }

    /**
     * Adds a job for a RabbitMQ queue. Needs the destination column on the service's outbox table.
     * The job is plain JSON, with no "type" field.
     */
    public void addJob(String queue, Message job) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Outbox.addJob must run inside the transaction that makes the change");
        }
        jdbc.sql("""
                        INSERT INTO outbox (topic, message_key, payload, destination, traceparent)
                        VALUES (:queue, :key, :payload::jsonb, 'RABBIT', :traceparent)
                        """)
                .param("queue", queue)
                .param("key", job.orderId().toString())
                .param("payload", json.writeValueAsString(job))
                .param("traceparent", traces.current(), Types.VARCHAR)
                .update();
    }
}
