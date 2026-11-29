package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.Queues;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.ConfirmTooLate;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldConfirmed;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldExpired;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed.Reason;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentRefunded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentUnknown;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Every order that ends in a status the buyer hears about queues one job in the same transaction, and only once. */
class NotificationJobTests extends KafkaTestBase {

    private final Instant expiresAt = Instant.now().plus(10, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MICROS);

    @Autowired
    AmqpAdmin amqp;

    @Autowired
    RabbitTemplate rabbit;

    @Test
    void aConfirmedOrderQueuesOneConfirmedJobThatReachesTheQueue() {
        amqp.purgeQueue(Queues.NOTIFICATION_JOBS);
        UUID order = payingOrder();
        publish(new PaymentSucceeded(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.CONFIRMING);
        assertThat(kinds(order)).isEmpty();

        publish(new HoldConfirmed(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.CONFIRMED);

        assertThat(kinds(order)).containsExactly("CONFIRMED");
        assertThat(jdbc.sql("SELECT payload->>'buyerId' FROM outbox WHERE destination = 'RABBIT' AND message_key = :key")
                .param("key", order.toString()).query(String.class).single()).isEqualTo("alice");
        Message delivered = rabbit.receive(Queues.NOTIFICATION_JOBS, 10_000);
        assertThat(delivered).isNotNull();
        NotificationJob job = json.readValue(new String(delivered.getBody()), NotificationJob.class);
        assertThat(job.orderId()).isEqualTo(order);
        assertThat(job.kind()).isEqualTo(NotificationJob.Kind.CONFIRMED);
    }

    @Test
    void aRepeatedConfirmationQueuesNoSecondJob() {
        UUID order = payingOrder();
        publish(new PaymentSucceeded(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.CONFIRMING);
        publish(new HoldConfirmed(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.CONFIRMED);

        UUID sameMessage = UUID.randomUUID();
        publish(new HoldConfirmed(sameMessage, order));
        publish(new HoldConfirmed(sameMessage, order));
        awaitHandled(new HoldConfirmed(UUID.randomUUID(), order));

        assertThat(kinds(order)).containsExactly("CONFIRMED");
    }

    @Test
    void aDeclinedPaymentQueuesOnePaymentFailedJob() {
        UUID order = payingOrder();

        publish(new PaymentFailed(UUID.randomUUID(), order, Reason.DECLINED));
        awaitStatus(order, OrderStatus.PAYMENT_FAILED);
        awaitHandled(new PaymentFailed(UUID.randomUUID(), order, Reason.BANK_UNAVAILABLE));

        assertThat(kinds(order)).containsExactly("PAYMENT_FAILED");
    }

    @Test
    void aRefundedOrderQueuesOneRefundedJobAfterItsExpiredJob() {
        UUID order = payingOrder();
        publish(new PaymentUnknown(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.PAYMENT_CHECKING);
        publish(new HoldExpired(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.EXPIRED);
        publish(new PaymentSucceeded(UUID.randomUUID(), order));
        publish(new ConfirmTooLate(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.REFUND_PENDING);
        assertThat(kinds(order)).containsExactly("EXPIRED");

        publish(new PaymentRefunded(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.REFUNDED);
        awaitHandled(new PaymentRefunded(UUID.randomUUID(), order));

        assertThat(kinds(order)).containsExactly("EXPIRED", "REFUNDED");
    }

    @Test
    void anExpiryWhilePendingQueuesOneExpiredJob() {
        UUID order = place("alice", "key-" + UUID.randomUUID(), 2);

        publish(new HoldExpired(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.EXPIRED);
        awaitHandled(new HoldExpired(UUID.randomUUID(), order));

        assertThat(kinds(order)).containsExactly("EXPIRED");
    }

    @Test
    void anExpiryWhileHeldQueuesOneExpiredJob() {
        UUID order = heldOrder();

        publish(new HoldExpired(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.EXPIRED);
        awaitHandled(new HoldExpired(UUID.randomUUID(), order));

        assertThat(kinds(order)).containsExactly("EXPIRED");
    }

    @Test
    void aPaymentThatCameTooLateQueuesOneExpiredJob() {
        UUID order = payingOrder();

        publish(new PaymentFailed(UUID.randomUUID(), order, Reason.TOO_LATE));
        awaitStatus(order, OrderStatus.EXPIRED);
        awaitHandled(new PaymentFailed(UUID.randomUUID(), order, Reason.TOO_LATE));

        assertThat(kinds(order)).containsExactly("EXPIRED");
    }

    @Test
    void theAddressTravelsWithTheJobAndAReplayWithAnotherOneKeepsTheFirst() {
        String key = "key-" + UUID.randomUUID();
        UUID order = orderIdOf(postWithEmail("alice", key, "first@example.com"));
        assertThat(orderIdOf(postWithEmail("alice", key, "second@example.com"))).isEqualTo(order);

        publish(new HoldExpired(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.EXPIRED);

        assertThat(payloadField(order, "email")).isEqualTo("first@example.com");
        assertThat(payloadField(order, "categoryId")).isEqualTo(CATEGORY.toString());
        assertThat(payloadField(order, "quantity")).isEqualTo("2");
    }

    @Test
    void anOrderPlacedWithoutAnAddressQueuesAJobWithNone() {
        UUID order = place("alice", "key-" + UUID.randomUUID(), 2);

        publish(new HoldExpired(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.EXPIRED);

        assertThat(payloadField(order, "email")).isNull();
    }

    @Test
    void statusesTheBuyerIsNotToldAboutQueueNothing() {
        UUID held = heldOrder();
        UUID soldOut = place("bob", "key-" + UUID.randomUUID(), 2);
        publish(new HoldRejected(UUID.randomUUID(), soldOut, HoldRejected.Reason.SOLD_OUT));
        awaitStatus(soldOut, OrderStatus.SOLD_OUT);

        assertThat(kinds(held)).isEmpty();
        assertThat(kinds(soldOut)).isEmpty();
    }

    /**
     * Publishes an event and waits until Order has read it. Events of one order stay in sequence, so anything
     * sent before it has been read too, and a job wrongly queued by them would already be on the table.
     */
    private void awaitHandled(InventoryEvent event) {
        publish(event);
        awaitInboxRow(event.messageId());
    }

    private void awaitHandled(PaymentEvent event) {
        publish(event);
        awaitInboxRow(event.messageId());
    }

    private void awaitInboxRow(UUID messageId) {
        await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.sql("SELECT count(*) FROM inbox WHERE message_id = :id")
                .param("id", messageId).query(Long.class).single() == 1L);
    }

    private MvcTestResult postWithEmail(String buyer, String key, String email) {
        return mvc.post().uri("/orders")
                .header("X-Buyer-Id", buyer)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"categoryId\":\"" + CATEGORY + "\",\"quantity\":2,\"email\":\"" + email + "\"}")
                .exchange();
    }

    /** The field of the order's one job, or null when the job has none; single() would reject a null value. */
    private String payloadField(UUID order, String field) {
        List<String> values = jdbc.sql("SELECT payload->>'" + field + "' FROM outbox WHERE destination = 'RABBIT' AND message_key = :key")
                .param("key", order.toString())
                .query(String.class)
                .list();
        assertThat(values).hasSize(1);
        return values.get(0);
    }

    private List<String> kinds(UUID order) {
        return jdbc.sql("SELECT payload->>'kind' FROM outbox WHERE destination = 'RABBIT' AND message_key = :key ORDER BY id")
                .param("key", order.toString())
                .query(String.class)
                .list();
    }

    private UUID heldOrder() {
        UUID order = place("alice", "key-" + UUID.randomUUID(), 2);
        publish(new TicketsHeld(UUID.randomUUID(), order, expiresAt, 300_000L));
        awaitStatus(order, OrderStatus.HELD);
        return order;
    }

    private UUID payingOrder() {
        UUID order = heldOrder();
        assertThat(mvc.post().uri("/orders/" + order + "/pay")
                .header("X-Buyer-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentMethod\":\"tok_ok\"}")
                .exchange()).hasStatus(HttpStatus.ACCEPTED);
        return order;
    }
}
