package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldExpired;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected.Reason;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;

class EventHandlingTests extends KafkaTestBase {

    private final Instant expiresAt = Instant.now().plus(10, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MICROS);

    @Test
    void theSameEventDeliveredTwiceChangesTheOrderOnce() {
        UUID orderId = place("alice", "key-1", 2);
        UUID heldId = UUID.randomUUID();
        publish(new TicketsHeld(heldId, orderId, expiresAt, 300_000L));
        awaitStatus(orderId, OrderStatus.HELD);

        // Back to PENDING, so only the inbox, not the status guard, can stop the repeat.
        jdbc.sql("UPDATE orders SET status = 'PENDING', hold_expires_at = NULL WHERE id = :id")
                .param("id", orderId).update();
        publish(new TicketsHeld(heldId, orderId, expiresAt, 300_000L));
        // Same key, so same partition: this is handled after the repeat.
        publish(new HoldRejected(UUID.randomUUID(), orderId, Reason.SOLD_OUT));

        awaitStatus(orderId, OrderStatus.SOLD_OUT);
        assertThat(count("inbox")).isEqualTo(2L);
    }

    /** The relay sends a traceparent header, which an event sent without one never exercises. */
    @Test
    void anInventoryEventWithATraceparentHeaderIsHandled() {
        UUID orderId = place("alice", "key-1", 2);
        var record = new ProducerRecord<>(Topics.INVENTORY_EVENTS, orderId.toString(), json.writerFor(InventoryEvent.class)
                .writeValueAsString(new HoldRejected(UUID.randomUUID(), orderId, Reason.SOLD_OUT)));
        record.headers().add("traceparent",
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01".getBytes(StandardCharsets.UTF_8));

        kafkaTemplate.send(record).join();

        awaitStatus(orderId, OrderStatus.SOLD_OUT);
    }

    @Test
    void soldOutRejectionMarksTheOrderSoldOut() {
        UUID orderId = place("alice", "key-1", 2);

        publish(new HoldRejected(UUID.randomUUID(), orderId, Reason.SOLD_OUT));

        awaitStatus(orderId, OrderStatus.SOLD_OUT);
        assertThat(get(orderId, "alice")).bodyJson().extractingPath("$.failureReason").isNull();
    }

    @Test
    void unknownCategoryFailsTheOrderWithTheReason() {
        UUID orderId = place("alice", "key-1", 2);

        publish(new HoldRejected(UUID.randomUUID(), orderId, Reason.UNKNOWN_CATEGORY));

        awaitStatus(orderId, OrderStatus.FAILED);
        assertThat(get(orderId, "alice")).bodyJson().extractingPath("$.failureReason").isEqualTo("UNKNOWN_CATEGORY");
    }

    @Test
    void anEventThatDoesNotFitTheCurrentStatusLeavesTheOrderAlone() {
        UUID orderId = place("alice", "key-1", 2);
        publish(new HoldRejected(UUID.randomUUID(), orderId, Reason.SOLD_OUT));
        awaitStatus(orderId, OrderStatus.SOLD_OUT);
        UUID heldId = UUID.randomUUID();

        publish(new TicketsHeld(heldId, orderId, expiresAt, 300_000L));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(jdbc.sql("SELECT count(*) FROM inbox WHERE message_id = :id")
                        .param("id", heldId).query(Long.class).single()).isEqualTo(1L));

        assertThat(statusOf(orderId)).isEqualTo(OrderStatus.SOLD_OUT);
        assertThat(jdbc.sql("SELECT hold_expires_at IS NULL FROM orders WHERE id = :id")
                .param("id", orderId).query(Boolean.class).single()).isTrue();
    }

    @Test
    void anExpiryThatOvertakesTheHeldEventStillEndsExpired() {
        UUID orderId = place("alice", "key-1", 2);

        publish(new HoldExpired(UUID.randomUUID(), orderId));
        awaitStatus(orderId, OrderStatus.EXPIRED);
        publish(new TicketsHeld(UUID.randomUUID(), orderId, expiresAt, 300_000L));

        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(statusOf(orderId)).isEqualTo(OrderStatus.EXPIRED));
    }
}
