package io.github.felixsimbolon.rebut.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import io.github.felixsimbolon.rebut.contracts.Queues;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob.Kind;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.json.JsonMapper;

@NotificationTest
@ExtendWith(OutputCaptureExtension.class)
class NotificationFlowTests {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    RabbitTemplate rabbit;

    @Autowired
    AmqpAdmin amqp;

    @Autowired
    JsonMapper json;

    @Autowired
    MeterRegistry metrics;

    @MockitoSpyBean
    Notifications notifications;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE notifications").update();
        amqp.purgeQueue(Queues.NOTIFICATION_JOBS);
        amqp.purgeQueue(Queues.NOTIFICATION_JOBS_DLQ);
    }

    @Test
    void aJobLeadsToOneRowAndOneCountedNotification(CapturedOutput output) {
        double before = sent(Kind.CONFIRMED);
        NotificationJob job = job(Kind.CONFIRMED);

        publish(job);

        await().atMost(Duration.ofSeconds(30)).until(() -> rows(job.orderId()) == 1);
        await().atMost(Duration.ofSeconds(30)).until(() -> sent(Kind.CONFIRMED) == before + 1);
        assertThat(output).contains("notification sent kind=CONFIRMED order=" + job.orderId() + " buyer=alice");
        assertThat(jdbc.sql("SELECT buyer_id FROM notifications WHERE order_id = :id AND kind = 'CONFIRMED'")
                .param("id", job.orderId()).query(String.class).single()).isEqualTo("alice");
    }

    @Test
    void theSameJobDeliveredTwiceNotifiesOnce(CapturedOutput output) {
        double sentBefore = sent(Kind.REFUNDED);
        double duplicatesBefore = duplicates(Kind.REFUNDED);
        NotificationJob job = job(Kind.REFUNDED);

        publish(job);
        publish(job);

        await().atMost(Duration.ofSeconds(30)).until(() -> duplicates(Kind.REFUNDED) == duplicatesBefore + 1);
        assertThat(rows(job.orderId())).isEqualTo(1);
        assertThat(sent(Kind.REFUNDED)).isEqualTo(sentBefore + 1);
        assertThat(output.getAll().split("notification sent kind=REFUNDED order=" + job.orderId(), -1)).hasSize(2);
    }

    @Test
    void aNewJobForTheSameOrderAndKindIsSkippedButAnotherKindIsNot() {
        NotificationJob first = job(Kind.EXPIRED);
        publish(first);
        await().atMost(Duration.ofSeconds(30)).until(() -> rows(first.orderId()) == 1);

        publish(new NotificationJob(UUID.randomUUID(), first.orderId(), "alice", Kind.EXPIRED, Instant.now(), null, null, null));
        publish(new NotificationJob(UUID.randomUUID(), first.orderId(), "alice", Kind.REFUNDED, Instant.now(), null, null, null));

        await().atMost(Duration.ofSeconds(30)).until(() -> rows(first.orderId()) == 2);
        assertThat(jdbc.sql("SELECT count(*) FROM notifications WHERE order_id = :id AND kind = 'EXPIRED'")
                .param("id", first.orderId()).query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void aJobThatFailsOnceIsRetriedAndNotified() {
        doThrow(new IllegalStateException("database hiccup")).doCallRealMethod().when(notifications).send(any());
        NotificationJob job = job(Kind.PAYMENT_FAILED);

        publish(job);

        await().atMost(Duration.ofSeconds(30)).until(() -> rows(job.orderId()) == 1);
        verify(notifications, times(2)).send(any());
        assertThat(deadLetters()).isZero();
    }

    @Test
    void aJobThatKeepsFailingEndsInTheDeadLetterQueueAfterItsRetries() {
        doThrow(new IllegalStateException("database down")).when(notifications).send(any());
        NotificationJob job = job(Kind.CONFIRMED);

        publish(job);

        await().atMost(Duration.ofSeconds(30)).until(() -> deadLetters() == 1);
        // One try plus max-retries (3) retries.
        verify(notifications, times(4)).send(any());
        Message parked = rabbit.receive(Queues.NOTIFICATION_JOBS_DLQ, 5_000);
        assertThat(parked).isNotNull();
        assertThat(new String(parked.getBody())).contains(job.orderId().toString());
        assertThat(rows(job.orderId())).isZero();
        assertThat(amqp.getQueueInfo(Queues.NOTIFICATION_JOBS).getMessageCount()).isZero();
    }

    @Test
    void aMalformedPayloadEndsInTheDeadLetterQueue() {
        rabbit.convertAndSend("", Queues.NOTIFICATION_JOBS, "{not json");

        await().atMost(Duration.ofSeconds(30)).until(() -> deadLetters() == 1);
        assertThat(amqp.getQueueInfo(Queues.NOTIFICATION_JOBS).getMessageCount()).isZero();
    }

    private NotificationJob job(Kind kind) {
        return new NotificationJob(UUID.randomUUID(), UUID.randomUUID(), "alice", kind, Instant.now(), null, null, null);
    }

    private void publish(NotificationJob job) {
        rabbit.convertAndSend("", Queues.NOTIFICATION_JOBS, json.writeValueAsString(job));
    }

    private long rows(UUID order) {
        return jdbc.sql("SELECT count(*) FROM notifications WHERE order_id = :id").param("id", order)
                .query(Long.class).single();
    }

    private double sent(Kind kind) {
        return metrics.get("notification.sent").tag("kind", kind.name()).counter().count();
    }

    private double duplicates(Kind kind) {
        return metrics.get("notification.duplicate").tag("kind", kind.name()).counter().count();
    }

    private long deadLetters() {
        return amqp.getQueueInfo(Queues.NOTIFICATION_JOBS_DLQ).getMessageCount();
    }
}
