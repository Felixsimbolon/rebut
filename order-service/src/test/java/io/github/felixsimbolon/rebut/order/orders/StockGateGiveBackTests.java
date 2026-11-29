package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.ConfirmTooLate;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldExpired;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected.Reason;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentRefunded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** An order that took from the counter adds its tickets back once, after the status change that returns them to sale. */
class StockGateGiveBackTests extends StockGateTestBase {

    private final Instant expiresAt = Instant.now().plus(10, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MICROS);

    @Test
    void soldOutFromInventoryGivesBack() {
        UUID order = takingOrder("alice", 2);

        publish(new HoldRejected(UUID.randomUUID(), order, Reason.SOLD_OUT));

        awaitStatus(order, OrderStatus.SOLD_OUT);
        awaitCounter(5);
    }

    @Test
    void failedFromInventoryGivesBack() {
        UUID order = takingOrder("alice", 2);

        publish(new HoldRejected(UUID.randomUUID(), order, Reason.UNKNOWN_CATEGORY));

        awaitStatus(order, OrderStatus.FAILED);
        awaitCounter(5);
    }

    @Test
    void expiredGivesBackOnce() {
        UUID order = takingOrder("alice", 2);
        publish(new TicketsHeld(UUID.randomUUID(), order, expiresAt, 300_000L));
        awaitStatus(order, OrderStatus.HELD);

        publish(new HoldExpired(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.EXPIRED);
        awaitCounter(5);

        publishAgainAndWaitUntilHandled(new HoldExpired(UUID.randomUUID(), order));
        assertThat(counter(CATEGORY)).isEqualTo(5);
    }

    @Test
    void paymentFailedGivesBackOnce() {
        UUID order = takingOrder("alice", 2);
        publish(new TicketsHeld(UUID.randomUUID(), order, expiresAt, 300_000L));
        awaitStatus(order, OrderStatus.HELD);
        pay(order, "alice");

        publish(new PaymentFailed(UUID.randomUUID(), order, PaymentFailed.Reason.DECLINED));
        awaitStatus(order, OrderStatus.PAYMENT_FAILED);
        awaitCounter(5);

        publishAgainAndWaitUntilHandled(new PaymentFailed(UUID.randomUUID(), order, PaymentFailed.Reason.DECLINED));
        assertThat(counter(CATEGORY)).isEqualTo(5);
    }

    @Test
    void cancelGivesBackOnceAndALateExpiryDoesNotGiveBackAgain() {
        UUID order = takingOrder("alice", 2);
        publish(new TicketsHeld(UUID.randomUUID(), order, expiresAt, 300_000L));
        awaitStatus(order, OrderStatus.HELD);

        mvc.post().uri("/orders/" + order + "/cancel").header("X-Buyer-Id", "alice").exchange();
        awaitCounter(5);

        publishAgainAndWaitUntilHandled(new HoldExpired(UUID.randomUUID(), order));
        assertThat(statusOf(order)).isEqualTo(OrderStatus.CANCELLED);
        assertThat(counter(CATEGORY)).isEqualTo(5);
    }

    @Test
    void anOrderThatTookNothingGivesNothingBack() {
        UUID order = place("alice", "key-" + UUID.randomUUID(), 2);
        setCounter(CATEGORY, 5);
        assertThat(tookStock(order)).isFalse();

        publish(new HoldRejected(UUID.randomUUID(), order, Reason.SOLD_OUT));

        awaitStatus(order, OrderStatus.SOLD_OUT);
        publishAgainAndWaitUntilHandled(new HoldRejected(UUID.randomUUID(), order, Reason.SOLD_OUT));
        assertThat(counter(CATEGORY)).isEqualTo(5);
    }

    @Test
    void aRefundedOrderThatWentThroughExpiredGaveBackOnlyAtExpired() {
        UUID order = takingOrder("alice", 2);
        publish(new TicketsHeld(UUID.randomUUID(), order, expiresAt, 300_000L));
        awaitStatus(order, OrderStatus.HELD);
        pay(order, "alice");
        publish(new HoldExpired(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.EXPIRED);
        awaitCounter(5);

        publish(new PaymentSucceeded(UUID.randomUUID(), order));
        publish(new ConfirmTooLate(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.REFUND_PENDING);
        publish(new PaymentRefunded(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.REFUNDED);

        assertThat(counter(CATEGORY)).isEqualTo(5);
    }

    @Test
    void aGiveBackWhileRedisIsPausedIsLostAndTheStatusStillChanges() {
        UUID order = takingOrder("alice", 2);
        pauseRedis();

        publish(new HoldRejected(UUID.randomUUID(), order, Reason.SOLD_OUT));

        awaitStatus(order, OrderStatus.SOLD_OUT);
    }

    private UUID takingOrder(String buyer, int quantity) {
        setCounter(CATEGORY, 5);
        UUID order = place(buyer, "key-" + UUID.randomUUID(), quantity);
        assertThat(counter(CATEGORY)).isEqualTo(5 - quantity);
        assertThat(tookStock(order)).isTrue();
        return order;
    }

    private void pay(UUID order, String buyer) {
        mvc.post().uri("/orders/" + order + "/pay")
                .header("X-Buyer-Id", buyer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentMethod\":\"tok_ok\"}")
                .exchange();
    }

    private void awaitCounter(long expected) {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(counter(CATEGORY)).isEqualTo(expected));
    }

    /** The repeat changes no row, so it must change no counter either; the inbox row shows it was handled. */
    private void publishAgainAndWaitUntilHandled(io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent event) {
        long inbox = count("inbox");
        publish(event);
        await().atMost(Duration.ofSeconds(30)).until(() -> count("inbox") > inbox);
    }

    private void publishAgainAndWaitUntilHandled(io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent event) {
        long inbox = count("inbox");
        publish(event);
        await().atMost(Duration.ofSeconds(30)).until(() -> count("inbox") > inbox);
    }
}
