package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.ConfirmTooLate;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldConfirmed;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldExpired;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Cancelling a held order: only its buyer, only while HELD, once, and for good. */
class CancelTests extends KafkaTestBase {

    private final Instant expiresAt = Instant.now().plus(10, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MICROS);

    @Test
    void cancellingAHeldOrderEndsItAndQueuesTheRelease() {
        UUID order = heldOrder("alice");

        MvcTestResult result = cancel(order, "alice");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.orderId").isEqualTo(order.toString());
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("CANCELLED");
        assertThat(result).bodyJson().extractingPath("$.amount").isEqualTo(300000);
        assertThat(statusOf(order)).isEqualTo(OrderStatus.CANCELLED);
        assertThat(outboxTypes(order)).containsExactly("HoldTickets", "ReleaseHold");
        assertThat(get(order, "alice")).bodyJson().extractingPath("$.status").isEqualTo("CANCELLED");
    }

    @Test
    void cancellingSendsNoMailAndNoChargeCommand() {
        UUID order = heldOrder("alice");

        cancel(order, "alice");

        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE destination = 'RABBIT'").query(Long.class).single()).isZero();
        assertThat(outboxTypes(order)).doesNotContain("ChargePayment");
    }

    @Test
    void anotherBuyerOrAnUnknownOrderIsNotFoundAndNothingChanges() {
        UUID order = heldOrder("alice");

        assertThat(cancel(order, "bob")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(cancel(UUID.randomUUID(), "alice")).hasStatus(HttpStatus.NOT_FOUND);

        assertThat(statusOf(order)).isEqualTo(OrderStatus.HELD);
        assertThat(outboxTypes(order)).containsExactly("HoldTickets");
    }

    @Test
    void anOrderThatIsNotHeldIsRefusedWithAMessage() {
        UUID pending = place("alice", "key-" + UUID.randomUUID(), 2);

        MvcTestResult pendingResult = cancel(pending, "alice");
        assertThat(pendingResult).hasStatus(HttpStatus.CONFLICT);
        assertThat(pendingResult).bodyJson().extractingPath("$.message").asString().contains("PENDING");

        UUID paying = heldOrder("alice");
        pay(paying, "alice");
        MvcTestResult payingResult = cancel(paying, "alice");
        assertThat(payingResult).hasStatus(HttpStatus.CONFLICT);
        assertThat(payingResult).bodyJson().extractingPath("$.message").asString().contains("PAYING");

        assertThat(statusOf(pending)).isEqualTo(OrderStatus.PENDING);
        assertThat(statusOf(paying)).isEqualTo(OrderStatus.PAYING);
        assertThat(outboxTypes(paying)).containsExactly("HoldTickets", "ChargePayment");
    }

    @Test
    void cancellingTwiceQueuesOneRelease() {
        UUID order = heldOrder("alice");
        cancel(order, "alice");

        assertThat(cancel(order, "alice")).hasStatus(HttpStatus.CONFLICT);

        assertThat(outboxTypes(order)).containsExactly("HoldTickets", "ReleaseHold");
    }

    @Test
    void aCancelledOrderCannotBePaid() {
        UUID order = heldOrder("alice");
        cancel(order, "alice");

        assertThat(pay(order, "alice")).hasStatus(HttpStatus.CONFLICT);

        assertThat(statusOf(order)).isEqualTo(OrderStatus.CANCELLED);
        assertThat(outboxTypes(order)).doesNotContain("ChargePayment");
    }

    @Test
    void lateEventsDoNotBringACancelledOrderBack() {
        UUID order = heldOrder("alice");
        cancel(order, "alice");

        handled(new HoldExpired(UUID.randomUUID(), order));
        handled(new TicketsHeld(UUID.randomUUID(), order, expiresAt, 300_000L));
        handled(new HoldConfirmed(UUID.randomUUID(), order));
        handled(new ConfirmTooLate(UUID.randomUUID(), order));
        handled(new PaymentSucceeded(UUID.randomUUID(), order));
        handled(new PaymentFailed(UUID.randomUUID(), order, PaymentFailed.Reason.DECLINED));
        handled(new PaymentFailed(UUID.randomUUID(), order, PaymentFailed.Reason.TOO_LATE));

        assertThat(statusOf(order)).isEqualTo(OrderStatus.CANCELLED);
        assertThat(outboxTypes(order)).containsExactly("HoldTickets", "ReleaseHold");
    }

    @Test
    void cancelAndPayRacingLeaveExactlyOneWinner() throws Exception {
        for (int round = 0; round < 20; round++) {
            UUID order = heldOrder("alice");
            CountDownLatch start = new CountDownLatch(1);
            List<Future<HttpStatus>> answers = new ArrayList<>();
            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                answers.add(pool.submit(() -> {
                    start.await();
                    return HttpStatus.valueOf(cancel(order, "alice").getResponse().getStatus());
                }));
                answers.add(pool.submit(() -> {
                    start.await();
                    return HttpStatus.valueOf(pay(order, "alice").getResponse().getStatus());
                }));
                start.countDown();
                HttpStatus cancelled = answers.get(0).get();
                HttpStatus paid = answers.get(1).get();

                boolean cancelWon = cancelled == HttpStatus.OK;
                assertThat(cancelWon ? paid : cancelled).as("the loser is told 409, round %d", round)
                        .isEqualTo(HttpStatus.CONFLICT);
                assertThat(cancelWon ? cancelled : paid).as("the winner, round %d", round)
                        .isIn(HttpStatus.OK, HttpStatus.ACCEPTED);
                assertThat(statusOf(order)).isEqualTo(cancelWon ? OrderStatus.CANCELLED : OrderStatus.PAYING);
                assertThat(outboxTypes(order)).containsExactly("HoldTickets", cancelWon ? "ReleaseHold" : "ChargePayment");
            }
        }
    }

    private UUID heldOrder(String buyer) {
        UUID order = place(buyer, "key-" + UUID.randomUUID(), 2);
        publish(new TicketsHeld(UUID.randomUUID(), order, expiresAt, 300_000L));
        awaitStatus(order, OrderStatus.HELD);
        return order;
    }

    private MvcTestResult cancel(UUID order, String buyer) {
        return mvc.post().uri("/orders/" + order + "/cancel").header("X-Buyer-Id", buyer).exchange();
    }

    private MvcTestResult pay(UUID order, String buyer) {
        return mvc.post().uri("/orders/" + order + "/pay")
                .header("X-Buyer-Id", buyer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentMethod\":\"tok_ok\"}")
                .exchange();
    }

    /** The inbox row shows the listener processed the event, whatever it decided to do with it. */
    private void handled(InventoryEvent event) {
        long inbox = count("inbox");
        publish(event);
        await().atMost(Duration.ofSeconds(30)).until(() -> count("inbox") > inbox);
    }

    private void handled(PaymentEvent event) {
        long inbox = count("inbox");
        publish(event);
        await().atMost(Duration.ofSeconds(30)).until(() -> count("inbox") > inbox);
    }

    private List<String> outboxTypes(UUID order) {
        return jdbc.sql("SELECT payload->>'type' FROM outbox WHERE message_key = :key AND destination = 'KAFKA' ORDER BY id")
                .param("key", order.toString())
                .query(String.class)
                .list();
    }
}
