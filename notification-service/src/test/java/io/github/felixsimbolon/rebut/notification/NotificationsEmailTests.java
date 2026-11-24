package io.github.felixsimbolon.rebut.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob.Kind;
import io.github.felixsimbolon.rebut.notification.EmailComposer.Email;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The (order, kind) guard and the mail, with a stand-in for the table and the transaction, so no Docker is needed.
 * The stand-in keeps a row only if its transaction commits, which is what the real table does.
 */
@ExtendWith(OutputCaptureExtension.class)
class NotificationsEmailTests {

    private static final UUID CATEGORY = UUID.fromString("00000000-0000-7000-8000-000000000001");

    /** Rows become visible on commit and vanish on rollback; a second insert of a visible pair does nothing. */
    private static final class FakeTable implements SentRows, PlatformTransactionManager {

        final Set<String> committed = new HashSet<>();
        final Set<String> pending = new HashSet<>();
        boolean failNextCommit;

        @Override
        public boolean insert(NotificationJob job) {
            String key = job.orderId() + "/" + job.kind();
            return !committed.contains(key) && pending.add(key);
        }

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            return new SimpleTransactionStatus(true);
        }

        @Override
        public void commit(TransactionStatus status) {
            if (failNextCommit) {
                failNextCommit = false;
                pending.clear();
                throw new IllegalStateException("the database went away at commit");
            }
            committed.addAll(pending);
            pending.clear();
        }

        @Override
        public void rollback(TransactionStatus status) {
            pending.clear();
        }
    }

    private final FakeTable table = new FakeTable();
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final EmailSender sender = mock(EmailSender.class);
    private final Notifications notifications = new Notifications(table, new TransactionTemplate(table), metrics,
            new EmailComposer(id -> Optional.of("North stand")), sender);

    private NotificationJob job(UUID order, Kind kind, String email) {
        return new NotificationJob(UUID.randomUUID(), order, "you-1", kind, Instant.now(), CATEGORY, 2, email);
    }

    private double count(String name, Kind kind) {
        return metrics.get(name).tag("kind", kind.name()).counter().count();
    }

    @Test
    void aJobWithAnAddressIsMailedOnce() {
        UUID order = UUID.randomUUID();

        boolean first = notifications.send(job(order, Kind.CONFIRMED, "visitor@example.com"));

        assertThat(first).isTrue();
        ArgumentCaptor<Email> mail = ArgumentCaptor.forClass(Email.class);
        verify(sender).send(mail.capture());
        assertThat(mail.getValue().to()).isEqualTo("visitor@example.com");
        assertThat(mail.getValue().body()).contains("Order: " + order, "Category: North stand", "Tickets: 2");
        assertThat(table.committed).containsExactly(order + "/CONFIRMED");
        assertThat(count("notification.sent", Kind.CONFIRMED)).isEqualTo(1);
        assertThat(count("notification.email.sent", Kind.CONFIRMED)).isEqualTo(1);
    }

    @Test
    void aJobWithoutAnAddressOnlyLogsAndSendsNoMail(CapturedOutput output) {
        UUID order = UUID.randomUUID();

        assertThat(notifications.send(job(order, Kind.CONFIRMED, null))).isTrue();

        verify(sender, never()).send(any());
        assertThat(table.committed).containsExactly(order + "/CONFIRMED");
        assertThat(count("notification.email.sent", Kind.CONFIRMED)).isZero();
        assertThat(output).contains("notification sent kind=CONFIRMED order=" + order + " buyer=you-1");
    }

    @Test
    void theSameJobDeliveredTwiceIsMailedOnce() {
        NotificationJob job = job(UUID.randomUUID(), Kind.REFUNDED, "visitor@example.com");

        assertThat(notifications.send(job)).isTrue();
        assertThat(notifications.send(job)).isFalse();

        verify(sender, times(1)).send(any());
        assertThat(count("notification.duplicate", Kind.REFUNDED)).isEqualTo(1);
    }

    @Test
    void anotherJobForTheSameOrderAndKindIsNotMailedButAnotherKindIs() {
        UUID order = UUID.randomUUID();

        notifications.send(job(order, Kind.EXPIRED, "visitor@example.com"));
        assertThat(notifications.send(job(order, Kind.EXPIRED, "visitor@example.com"))).isFalse();
        assertThat(notifications.send(job(order, Kind.REFUNDED, "visitor@example.com"))).isTrue();

        verify(sender, times(2)).send(any());
    }

    @Test
    void aMailThatFailsLeavesNoRowSoTheRetryMailsAndRecords() {
        UUID order = UUID.randomUUID();
        NotificationJob job = job(order, Kind.CONFIRMED, "visitor@example.com");
        doThrow(new EmailNotSent("down")).doNothing().when(sender).send(any());

        assertThatThrownBy(() -> notifications.send(job)).isInstanceOf(EmailNotSent.class);
        assertThat(table.committed).isEmpty();
        assertThat(count("notification.email.failed", Kind.CONFIRMED)).isEqualTo(1);
        assertThat(count("notification.sent", Kind.CONFIRMED)).isZero();

        assertThat(notifications.send(job)).isTrue();
        assertThat(table.committed).containsExactly(order + "/CONFIRMED");
        verify(sender, times(2)).send(any());
        assertThat(count("notification.email.sent", Kind.CONFIRMED)).isEqualTo(1);
    }

    @Test
    void aMailThatWentOutBeforeAFailedCommitIsMailedAgainOnRedelivery() {
        UUID order = UUID.randomUUID();
        NotificationJob job = job(order, Kind.CONFIRMED, "visitor@example.com");
        doNothing().when(sender).send(any());
        table.failNextCommit = true;

        assertThatThrownBy(() -> notifications.send(job)).isInstanceOf(IllegalStateException.class);
        assertThat(table.committed).isEmpty();

        assertThat(notifications.send(job)).isTrue();
        // The stated worst case: the buyer gets two mails, and never none.
        verify(sender, times(2)).send(any());
        assertThat(table.committed).containsExactly(order + "/CONFIRMED");
    }

    @Test
    void theFullAddressNeverReachesTheLog(CapturedOutput output) {
        notifications.send(job(UUID.randomUUID(), Kind.CONFIRMED, "visitor@example.com"));

        assertThat(output).contains("email=v***@example.com");
        assertThat(output).doesNotContain("visitor@example.com");
    }
}
