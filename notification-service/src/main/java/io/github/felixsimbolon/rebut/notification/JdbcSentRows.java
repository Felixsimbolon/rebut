package io.github.felixsimbolon.rebut.notification;

import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** The primary key (order_id, kind) decides: of two inserts for the same pair, one waits for the other, then does nothing. */
@Component
class JdbcSentRows implements SentRows {

    private final JdbcClient jdbc;

    JdbcSentRows(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insert(NotificationJob job) {
        return jdbc.sql("""
                        INSERT INTO notifications (order_id, kind, buyer_id, message_id, occurred_at)
                        VALUES (:orderId, :kind, :buyerId, :messageId, :occurredAt)
                        ON CONFLICT (order_id, kind) DO NOTHING
                        """)
                .param("orderId", job.orderId())
                .param("kind", job.kind().name())
                .param("buyerId", job.buyerId())
                .param("messageId", job.messageId())
                .param("occurredAt", job.occurredAt().atOffset(ZoneOffset.UTC))
                .update() == 1;
    }
}
