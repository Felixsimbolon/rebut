package io.github.felixsimbolon.rebut.payment.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.ChargePayment;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.RefundPayment;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed.Reason;
import io.github.felixsimbolon.rebut.payment.MutableClock;
import io.github.felixsimbolon.rebut.payment.PaymentTest;
import io.github.felixsimbolon.rebut.payment.StubBank;
import io.github.felixsimbolon.rebut.payment.TestInfrastructure;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.felixsimbolon.rebut.payment.jobs.JobKind;
import io.github.felixsimbolon.rebut.payment.jobs.JobMessage;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Commands go in through Kafka, the bank is the stub over HTTP, and the outcomes are read back from
 * Kafka, the way Order will see them. Each test uses its own order id and starts with empty tables and queues.
 */
@PaymentTest
abstract class PaymentTestBase {

    static final String TOKEN_OK = "tok_ok";
    static final long AMOUNT = 300_000;

    private static final List<String> JOB_QUEUES = List.of(
            "payment.charge", "payment.charge.dlq", "payment.charge.wait.200ms", "payment.charge.wait.300ms",
            "payment.charge.wait.400ms", "payment.recheck", "payment.recheck.dlq", "payment.recheck.wait.200ms", "payment.recheck.wait.300ms",
            "payment.recheck.wait.400ms", "payment.refund", "payment.refund.dlq", "payment.refund.wait.200ms",
            "payment.refund.wait.300ms", "payment.refund.wait.400ms", "payment.payout", "payment.payout.dlq",
            "payment.payout.wait.200ms", "payment.payout.wait.300ms", "payment.payout.wait.400ms");

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    StubBank bank;

    @Autowired
    CircuitBreaker circuitBreaker;

    @Autowired
    Payments payments;

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    ConsumerFactory<String, String> consumerFactory;

    @Autowired
    JsonMapper json;

    @Autowired
    AmqpAdmin amqpAdmin;

    @Autowired
    RabbitTemplate rabbit;

    private Consumer<String, String> events;
    private final List<PaymentEvent> received = new ArrayList<>();

    @BeforeEach
    void resetEverything() {
        jdbc.sql("TRUNCATE payments, payouts, outbox, inbox").update();
        JOB_QUEUES.forEach(amqpAdmin::purgeQueue);
        clock.set(TestInfrastructure.START);
        bank.reset();
        circuitBreaker.reset();
        events = consumerFactory.createConsumer("test-" + UUID.randomUUID(), null);
        events.subscribe(List.of(Topics.PAYMENT_EVENTS));
        received.clear();
    }

    @AfterEach
    void stopListening() {
        events.close();
    }

    ChargePayment charge(UUID orderId, String token) {
        return new ChargePayment(UUID.randomUUID(), orderId, AMOUNT, token, clock.instant().plus(Duration.ofMinutes(10)));
    }

    void send(PaymentCommand command) {
        kafka.send(Topics.PAYMENT_COMMANDS, command.orderId().toString(),
                json.writerFor(PaymentCommand.class).writeValueAsString(command));
    }

    RefundPayment refundCommand(UUID orderId) {
        return new RefundPayment(UUID.randomUUID(), orderId);
    }

    /** Waits for the first event of the given type for this order. */
    <T extends PaymentEvent> T awaitEvent(UUID orderId, Class<T> type) {
        await().atMost(Duration.ofSeconds(30)).until(() -> {
            poll();
            return eventsFor(orderId).stream().anyMatch(type::isInstance);
        });
        return eventsFor(orderId).stream().filter(type::isInstance).map(type::cast).findFirst().orElseThrow();
    }

    PaymentFailed awaitFailed(UUID orderId, Reason reason) {
        PaymentFailed failed = awaitEvent(orderId, PaymentFailed.class);
        assertThat(failed.reason()).isEqualTo(reason);
        return failed;
    }

    /** Everything received so far for the order, in arrival order. */
    List<PaymentEvent> eventsFor(UUID orderId) {
        return received.stream().filter(e -> e.orderId().equals(orderId)).toList();
    }

    /** Keeps listening for a while and fails if the order's events change, to catch a duplicate sent late. */
    void assertEventsStayAt(UUID orderId, int count) {
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(6)).untilAsserted(() -> {
            poll();
            assertThat(eventsFor(orderId)).hasSize(count);
        });
    }

    private void poll() {
        for (ConsumerRecord<String, String> record : events.poll(Duration.ofMillis(200))) {
            received.add(json.readValue(record.value(), PaymentEvent.class));
        }
    }

    PaymentStatus statusOf(UUID orderId) {
        return payments.find(orderId).orElseThrow().status();
    }

    void awaitStatus(UUID orderId, PaymentStatus status) {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(payments.find(orderId)).hasValueSatisfying(p -> assertThat(p.status()).isEqualTo(status)));
    }

    long queued(String queue) {
        return amqpAdmin.getQueueInfo(queue).getMessageCount();
    }

    /** A payment row as a crash or an earlier step would have left it, written straight to the table. */
    void insertPayment(UUID order, String status, Instant holdExpiresAt, Instant updatedAt, Instant nextAttemptAt) {
        jdbc.sql("""
                        INSERT INTO payments (order_id, amount, payment_method, hold_expires_at, status, first_unknown_at,
                                              refund_started_at, next_attempt_at, created_at, updated_at)
                        VALUES (:id, :amount, 'tok_ok', :holdExpiresAt, :status, :firstUnknownAt, :refundStartedAt, :next,
                                :updatedAt, :updatedAt)
                        """)
                .param("id", order)
                .param("amount", AMOUNT)
                .param("holdExpiresAt", utc(holdExpiresAt))
                .param("status", status)
                .param("firstUnknownAt", status.equals("UNKNOWN") ? utc(updatedAt) : null)
                .param("refundStartedAt", status.equals("REFUND_PENDING") ? utc(updatedAt) : null)
                .param("next", nextAttemptAt == null ? null : utc(nextAttemptAt))
                .param("updatedAt", utc(updatedAt))
                .update();
    }

    /** Puts a job straight on its work queue, as if its wait had just run out. */
    void deliverJob(JobKind kind, UUID order, int attempt) {
        rabbit.convertAndSend("", kind.queue(), json.writeValueAsString(new JobMessage(order, attempt)));
    }

    static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
