package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.HoldTickets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

class OutboxToKafkaTests extends OrderTestBase {

    @Autowired
    KafkaContainer kafka;

    @Autowired
    JsonMapper json;

    @Test
    void thePublisherSendsTheHoldRequestToInventory() {
        try (KafkaConsumer<String, String> consumer = consumer(Topics.INVENTORY_COMMANDS)) {
            UUID orderId = place("alice", "key-1", 3);

            ConsumerRecord<String, String> record = awaitRecordFor(consumer, orderId);

            assertThat(record.key()).isEqualTo(orderId.toString());
            InventoryCommand command = json.readValue(record.value(), InventoryCommand.class);
            assertThat(command).isInstanceOfSatisfying(HoldTickets.class, hold -> {
                assertThat(hold.orderId()).isEqualTo(orderId);
                assertThat(hold.categoryId()).isEqualTo(CATEGORY);
                assertThat(hold.quantity()).isEqualTo(3);
            });
            assertThat(record.value()).contains("\"type\": \"HoldTickets\"");
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(jdbc.sql("SELECT bool_and(published_at IS NOT NULL) FROM outbox")
                            .query(Boolean.class).single()).isTrue());
        }
    }

    private KafkaConsumer<String, String> consumer(String topic) {
        KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"),
                new StringDeserializer(), new StringDeserializer());
        consumer.subscribe(List.of(topic));
        return consumer;
    }

    private ConsumerRecord<String, String> awaitRecordFor(KafkaConsumer<String, String> consumer, UUID orderId) {
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        await().atMost(Duration.ofSeconds(30)).until(() -> {
            consumer.poll(Duration.ofMillis(200)).forEach(record -> {
                if (record.key().equals(orderId.toString())) {
                    found.add(record);
                }
            });
            return !found.isEmpty();
        });
        return found.getFirst();
    }
}
