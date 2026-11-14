package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.HoldTickets;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldExpired;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class OrderFlowTests extends KafkaTestBase {

    @Test
    void thePublisherSendsTheHoldRequestToInventory() {
        try (KafkaConsumer<String, String> commands = consumer(Topics.INVENTORY_COMMANDS)) {
            UUID orderId = place("alice", "key-1", 3);

            ConsumerRecord<String, String> record = awaitRecordFor(commands, orderId);

            assertThat(record.key()).isEqualTo(orderId.toString());
            assertThat(record.value()).contains("\"type\": \"HoldTickets\"");
            InventoryCommand command = json.readValue(record.value(), InventoryCommand.class);
            assertThat(command).isInstanceOfSatisfying(HoldTickets.class, hold -> {
                assertThat(hold.orderId()).isEqualTo(orderId);
                assertThat(hold.categoryId()).isEqualTo(CATEGORY);
                assertThat(hold.quantity()).isEqualTo(3);
            });
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(jdbc.sql("SELECT bool_and(published_at IS NOT NULL) FROM outbox")
                            .query(Boolean.class).single()).isTrue());
        }
    }

    @Test
    void orderFollowsInventoryThroughHoldAndExpiry() {
        try (KafkaConsumer<String, String> commands = consumer(Topics.INVENTORY_COMMANDS)) {
            UUID orderId = place("alice", "key-1", 2);
            awaitRecordFor(commands, orderId);

            Instant expiresAt = Instant.now().plus(10, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MICROS);
            publish(new TicketsHeld(UUID.randomUUID(), orderId, expiresAt, 300_000L));
            awaitStatus(orderId, OrderStatus.HELD);

            MvcTestResult held = get(orderId, "alice");
            assertThat(held).bodyJson().extractingPath("$.status").isEqualTo("HELD");
            assertThat(holdExpiresAt(orderId)).isEqualTo(expiresAt);

            publish(new HoldExpired(UUID.randomUUID(), orderId));
            awaitStatus(orderId, OrderStatus.EXPIRED);
        }
    }

    private Instant holdExpiresAt(UUID orderId) {
        return jdbc.sql("SELECT hold_expires_at FROM orders WHERE id = :id")
                .param("id", orderId)
                .query((rs, row) -> rs.getObject("hold_expires_at", OffsetDateTime.class).toInstant())
                .single();
    }
}
