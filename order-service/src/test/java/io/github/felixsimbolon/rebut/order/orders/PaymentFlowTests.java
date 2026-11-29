package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.ConfirmTooLate;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldConfirmed;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldExpired;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed.Reason;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentRefunded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentUnknown;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Each test feeds the events Inventory and Payment would send and checks the status and the commands Order sends next. */
class PaymentFlowTests extends KafkaTestBase {

    private final Instant expiresAt = Instant.now().plus(10, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MICROS);

    @Test
    void payingAHeldOrderAsksPaymentToChargeTheHeldAmount() {
        UUID order = heldOrder();

        MvcTestResult result = pay(order, "alice", "tok_ok");

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("PAYING");
        assertThat(outboxTypes(order)).containsExactly("HoldTickets", "ChargePayment");
        String charge = lastOutboxPayload(order);
        assertThat(charge).contains("\"amount\": 300000", "\"paymentMethod\": \"tok_ok\"");
    }

    @Test
    void payingTwiceStartsOnePayment() {
        UUID order = heldOrder();
        pay(order, "alice", "tok_ok");

        MvcTestResult again = pay(order, "alice", "tok_ok");

        assertThat(again).hasStatus(HttpStatus.ACCEPTED);
        assertThat(outboxTypes(order)).containsExactly("HoldTickets", "ChargePayment");
    }

    @Test
    void onlyAHeldOrderOfThisBuyerCanBePaid() {
        UUID pending = place("alice", "key-pending", 2);

        assertThat(pay(pending, "alice", "tok_ok")).hasStatus(HttpStatus.CONFLICT);
        assertThat(pay(pending, "bob", "tok_ok")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.post().uri("/orders/" + pending + "/pay").header("X-Buyer-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void successfulPaymentIsConfirmedWithInventory() {
        UUID order = payingOrder();

        publish(new PaymentSucceeded(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.CONFIRMING);
        assertThat(outboxTypes(order)).endsWith("ConfirmHold");

        publish(new HoldConfirmed(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.CONFIRMED);
    }

    /** The relay sends a traceparent header, which an event sent without one never exercises. */
    @Test
    void aPaymentEventWithATraceparentHeaderIsHandled() {
        UUID order = payingOrder();
        var record = new ProducerRecord<>(Topics.PAYMENT_EVENTS, order.toString(), json.writerFor(PaymentEvent.class)
                .writeValueAsString(new PaymentSucceeded(UUID.randomUUID(), order)));
        record.headers().add("traceparent",
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01".getBytes(StandardCharsets.UTF_8));

        kafkaTemplate.send(record).join();

        awaitStatus(order, OrderStatus.CONFIRMING);
    }

    @Test
    void declinedPaymentReleasesTheTickets() {
        UUID order = payingOrder();

        publish(new PaymentFailed(UUID.randomUUID(), order, Reason.DECLINED));

        awaitStatus(order, OrderStatus.PAYMENT_FAILED);
        assertThat(outboxTypes(order)).endsWith("ReleaseHold");
    }

    @Test
    void unknownPaymentIsCheckedAndThenConfirmed() {
        UUID order = payingOrder();

        publish(new PaymentUnknown(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.PAYMENT_CHECKING);
        publish(new PaymentSucceeded(UUID.randomUUID(), order));

        awaitStatus(order, OrderStatus.CONFIRMING);
    }

    @Test
    void paymentTooLateEndsTheOrderExpired() {
        UUID order = payingOrder();

        publish(new PaymentFailed(UUID.randomUUID(), order, Reason.TOO_LATE));

        awaitStatus(order, OrderStatus.EXPIRED);
        assertThat(outboxTypes(order)).endsWith("ReleaseHold");
    }

    @Test
    void moneyTakenAfterTheHoldExpiredIsRefunded() {
        UUID order = payingOrder();
        publish(new PaymentUnknown(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.PAYMENT_CHECKING);
        publish(new HoldExpired(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.EXPIRED);

        publish(new PaymentSucceeded(UUID.randomUUID(), order));
        await().atMost(Duration.ofSeconds(30)).until(() -> outboxTypes(order).getLast().equals("ConfirmHold"));
        assertThat(statusOf(order)).isEqualTo(OrderStatus.EXPIRED);

        publish(new ConfirmTooLate(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.REFUND_PENDING);
        assertThat(outboxTypes(order)).endsWith("RefundPayment");

        publish(new PaymentRefunded(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.REFUNDED);
    }

    @Test
    void anExpiryDuringConfirmLeavesTheDecisionToInventory() {
        UUID order = payingOrder();
        publish(new PaymentSucceeded(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.CONFIRMING);

        publish(new HoldExpired(UUID.randomUUID(), order));
        publish(new ConfirmTooLate(UUID.randomUUID(), order));

        awaitStatus(order, OrderStatus.REFUND_PENDING);
    }

    @Test
    void anExpiredOrderThatNeverPaidIgnoresPaymentEvents() {
        UUID order = heldOrder();
        publish(new HoldExpired(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.EXPIRED);
        UUID stray = UUID.randomUUID();

        publish(new PaymentSucceeded(stray, order));
        await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.sql("SELECT count(*) FROM inbox WHERE message_id = :id")
                .param("id", stray).query(Long.class).single() == 1L);

        assertThat(statusOf(order)).isEqualTo(OrderStatus.EXPIRED);
        assertThat(outboxTypes(order)).containsExactly("HoldTickets");
    }

    private UUID heldOrder() {
        UUID order = place("alice", "key-" + UUID.randomUUID(), 2);
        publish(new TicketsHeld(UUID.randomUUID(), order, expiresAt, 300_000L));
        awaitStatus(order, OrderStatus.HELD);
        return order;
    }

    private UUID payingOrder() {
        UUID order = heldOrder();
        assertThat(pay(order, "alice", "tok_ok")).hasStatus(HttpStatus.ACCEPTED);
        return order;
    }

    private MvcTestResult pay(UUID order, String buyer, String paymentMethod) {
        return mvc.post().uri("/orders/" + order + "/pay")
                .header("X-Buyer-Id", buyer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentMethod\":\"" + paymentMethod + "\"}")
                .exchange();
    }

    private List<String> outboxTypes(UUID order) {
        return jdbc.sql("SELECT payload->>'type' FROM outbox WHERE message_key = :key AND destination = 'KAFKA' ORDER BY id")
                .param("key", order.toString())
                .query(String.class)
                .list();
    }

    private String lastOutboxPayload(UUID order) {
        return jdbc.sql("SELECT payload::text FROM outbox WHERE message_key = :key ORDER BY id DESC LIMIT 1")
                .param("key", order.toString())
                .query(String.class)
                .single();
    }
}
