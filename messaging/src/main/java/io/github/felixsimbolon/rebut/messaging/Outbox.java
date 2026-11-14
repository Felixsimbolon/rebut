package io.github.felixsimbolon.rebut.messaging;

import io.github.felixsimbolon.rebut.contracts.Message;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * The "to send" list. A message added here is saved in the same transaction as the change
 * that caused it, so either both happen or neither does. OutboxPublisher sends it later.
 */
public class Outbox {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public Outbox(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * @param type the sealed interface the receiver reads the message as, so the JSON carries its "type" field
     */
    public <T extends Message> void add(String topic, Class<T> type, T message) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Outbox.add must run inside the transaction that makes the change");
        }
        jdbc.sql("INSERT INTO outbox (topic, message_key, payload) VALUES (:topic, :key, :payload::jsonb)")
                .param("topic", topic)
                .param("key", message.orderId().toString())
                .param("payload", json.writerFor(type).writeValueAsString(message))
                .update();
    }
}
