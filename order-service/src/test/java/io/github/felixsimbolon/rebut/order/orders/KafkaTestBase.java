package io.github.felixsimbolon.rebut.order.orders;

import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

abstract class KafkaTestBase extends OrderTestBase {

    @Autowired
    KafkaContainer kafka;

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    JsonMapper json;

    /** Sends the event the way Inventory would, keyed by order. */
    void publish(InventoryEvent event) {
        String payload = json.writerFor(InventoryEvent.class).writeValueAsString(event);
        kafkaTemplate.send(Topics.INVENTORY_EVENTS, event.orderId().toString(), payload).join();
    }

    /** Sends the event the way Payment would, keyed by order. */
    void publish(PaymentEvent event) {
        String payload = json.writerFor(PaymentEvent.class).writeValueAsString(event);
        kafkaTemplate.send(Topics.PAYMENT_EVENTS, event.orderId().toString(), payload).join();
    }

    KafkaConsumer<String, String> consumer(String topic) {
        KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"),
                new StringDeserializer(), new StringDeserializer());
        consumer.subscribe(List.of(topic));
        return consumer;
    }

    ConsumerRecord<String, String> awaitRecordFor(KafkaConsumer<String, String> consumer, UUID orderId) {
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

    OrderStatus statusOf(UUID orderId) {
        return OrderStatus.valueOf(jdbc.sql("SELECT status FROM orders WHERE id = :id")
                .param("id", orderId).query(String.class).single());
    }

    void awaitStatus(UUID orderId, OrderStatus expected) {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                org.assertj.core.api.Assertions.assertThat(statusOf(orderId)).isEqualTo(expected));
    }
}
