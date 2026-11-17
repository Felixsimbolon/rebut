package io.github.felixsimbolon.rebut.notification;

import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob.Kind;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The log line stands in for an email. RabbitMQ delivers a job at least once, so the same job can arrive
 * twice; the unique key on (order, kind) lets only the first delivery insert a row, and only that one logs.
 */
@Service
class Notifications {

    private static final Logger log = LoggerFactory.getLogger(Notifications.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Map<Kind, Counter> sent = new EnumMap<>(Kind.class);
    private final Map<Kind, Counter> duplicates = new EnumMap<>(Kind.class);

    Notifications(JdbcClient jdbc, TransactionTemplate tx, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.tx = tx;
        for (Kind kind : Kind.values()) {
            sent.put(kind, Counter.builder("notification.sent")
                    .description("Notifications sent, once per order and kind")
                    .tag("kind", kind.name())
                    .register(metrics));
            duplicates.put(kind, Counter.builder("notification.duplicate")
                    .description("Jobs skipped because that order and kind was already notified")
                    .tag("kind", kind.name())
                    .register(metrics));
        }
    }

    /** Returns true if this call sent the notification, false if an earlier one already had. */
    boolean send(NotificationJob job) {
        boolean first = Boolean.TRUE.equals(tx.execute(status -> jdbc.sql("""
                        INSERT INTO notifications (order_id, kind, buyer_id, message_id, occurred_at)
                        VALUES (:orderId, :kind, :buyerId, :messageId, :occurredAt)
                        ON CONFLICT (order_id, kind) DO NOTHING
                        """)
                .param("orderId", job.orderId())
                .param("kind", job.kind().name())
                .param("buyerId", job.buyerId())
                .param("messageId", job.messageId())
                .param("occurredAt", job.occurredAt().atOffset(ZoneOffset.UTC))
                .update() == 1));
        if (first) {
            sent.get(job.kind()).increment();
            log.info("notification sent kind={} order={} buyer={}", job.kind(), job.orderId(), job.buyerId());
        } else {
            duplicates.get(job.kind()).increment();
            log.info("notification skipped, already sent kind={} order={}", job.kind(), job.orderId());
        }
        return first;
    }
}
