package io.github.felixsimbolon.rebut.notification;

import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob.Kind;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * RabbitMQ delivers a job at least once, so the unique key on (order, kind) lets only the first delivery notify. A job with
 * an address is mailed; one without (simulated buyers, bots) only gets the log line.
 *
 * The mail goes out before the commit: a failed send rolls the row back and the job is retried, but a crash after the send
 * and before the commit mails again on redelivery. So the worst case is a duplicate mail, never a missing one.
 */
@Service
class Notifications {

    private static final Logger log = LoggerFactory.getLogger(Notifications.class);

    private final SentRows rows;
    private final TransactionTemplate tx;
    private final Map<Kind, Counter> sent = new EnumMap<>(Kind.class);
    private final Map<Kind, Counter> duplicates = new EnumMap<>(Kind.class);
    private final Map<Kind, Counter> mailed = new EnumMap<>(Kind.class);
    private final Map<Kind, Counter> mailFailed = new EnumMap<>(Kind.class);
    private final EmailComposer composer;
    private final EmailSender mail;

    Notifications(SentRows rows, TransactionTemplate tx, MeterRegistry metrics, EmailComposer composer, EmailSender mail) {
        this.rows = rows;
        this.tx = tx;
        this.composer = composer;
        this.mail = mail;
        for (Kind kind : Kind.values()) {
            sent.put(kind, Counter.builder("notification.sent")
                    .description("Notifications sent, once per order and kind")
                    .tag("kind", kind.name())
                    .register(metrics));
            duplicates.put(kind, Counter.builder("notification.duplicate")
                    .description("Jobs skipped because that order and kind was already notified")
                    .tag("kind", kind.name())
                    .register(metrics));
            mailed.put(kind, Counter.builder("notification.email.sent")
                    .description("Mails the SMTP server took, one per order and kind unless a crash made a duplicate")
                    .tag("kind", kind.name())
                    .register(metrics));
            mailFailed.put(kind, Counter.builder("notification.email.failed")
                    .description("Mails the SMTP server did not take; the job is retried")
                    .tag("kind", kind.name())
                    .register(metrics));
        }
    }

    /** Returns true if this call sent the notification, false if an earlier one already had. */
    boolean send(NotificationJob job) {
        // Composed before the transaction: the category lookup is a network call and must not hold a connection.
        EmailComposer.Email email = job.email() == null ? null : composer.compose(job);
        boolean first = Boolean.TRUE.equals(tx.execute(status -> {
            boolean inserted = rows.insert(job);
            if (inserted && email != null) {
                deliver(job.kind(), email);
            }
            return inserted;
        }));
        if (first) {
            sent.get(job.kind()).increment();
            if (email == null) {
                log.info("notification sent kind={} order={} buyer={}", job.kind(), job.orderId(), job.buyerId());
            } else {
                log.info("notification sent kind={} order={} buyer={} email={}", job.kind(), job.orderId(), job.buyerId(),
                        Mask.email(email.to()));
            }
        } else {
            duplicates.get(job.kind()).increment();
            log.info("notification skipped, already sent kind={} order={}", job.kind(), job.orderId());
        }
        return first;
    }

    private void deliver(Kind kind, EmailComposer.Email email) {
        try {
            mail.send(email);
        } catch (EmailNotSent e) {
            mailFailed.get(kind).increment();
            throw e;
        }
        mailed.get(kind).increment();
    }
}
