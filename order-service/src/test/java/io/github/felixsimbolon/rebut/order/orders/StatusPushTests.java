package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.Channels;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;

/** What reaches Redis when orders change status, with the stock gate off. */
class StatusPushTests extends KafkaTestBase {

    @Autowired
    RedisConnectionFactory connections;

    @Autowired
    @Qualifier("redis")
    GenericContainer<?> redisContainer;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    Orders orders;

    @Autowired
    MeterRegistry meters;

    private final List<String> received = new CopyOnWriteArrayList<>();
    private RedisMessageListenerContainer listener;
    private boolean paused;

    @BeforeEach
    void subscribe() throws Exception {
        listener = new RedisMessageListenerContainer();
        listener.setConnectionFactory(connections);
        listener.addMessageListener((message, pattern) ->
                received.add(new String(message.getBody(), StandardCharsets.UTF_8)), new ChannelTopic(Channels.ORDER_STATUS));
        listener.afterPropertiesSet();
        listener.start();
        await().atMost(Duration.ofSeconds(10)).until(listener::isListening);
    }

    @AfterEach
    void unsubscribe() throws Exception {
        if (paused) {
            redisContainer.getDockerClient().unpauseContainerCmd(redisContainer.getContainerId()).exec();
        }
        listener.destroy();
    }

    @Test
    void aCommittedChangeIsPublishedOnce() {
        UUID order = place("alice", "key-" + UUID.randomUUID(), 2);
        TicketsHeld held = held(order);
        publish(held);
        awaitStatus(order, OrderStatus.HELD);
        // The same event again changes nothing, so it must publish nothing.
        long inbox = count("inbox");
        publish(held);
        await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5)).until(() -> count("inbox") == inbox);

        assertThat(pay(order)).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(pay(order)).isEqualTo(HttpStatus.ACCEPTED);

        await().atMost(Duration.ofSeconds(10)).until(() -> messagesFor(order).size() >= 2);
        await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5)).until(() -> messagesFor(order).size() == 2);
        assertThat(messagesFor(order)).containsExactly(message(order, "HELD"), message(order, "PAYING"));
    }

    @Test
    void aRolledBackChangePublishesNothing() {
        UUID order = place("alice", "key-" + UUID.randomUUID(), 2);

        tx.executeWithoutResult(status -> {
            assertThat(orders.transition(order, OrderStatus.EXPIRED, OrderStatus.PENDING)).isTrue();
            status.setRollbackOnly();
        });
        // A later committed change arrives, so the subscription works and the rolled back one is not just late.
        orders.transition(order, OrderStatus.SOLD_OUT, OrderStatus.PENDING);

        await().atMost(Duration.ofSeconds(10)).until(() -> !messagesFor(order).isEmpty());
        assertThat(messagesFor(order)).containsExactly(message(order, "SOLD_OUT"));
    }

    @Test
    void withRedisDownOrdersStillChangeAndOrderStaysHealthy() {
        UUID order = place("alice", "key-" + UUID.randomUUID(), 2);
        publish(held(order));
        awaitStatus(order, OrderStatus.HELD);
        double failedBefore = failed();
        redisContainer.getDockerClient().pauseContainerCmd(redisContainer.getContainerId()).exec();
        paused = true;

        assertThat(mvc.post().uri("/orders/" + order + "/cancel").header("X-Buyer-Id", "alice").exchange())
                .hasStatus(HttpStatus.OK);

        assertThat(statusOf(order)).isEqualTo(OrderStatus.CANCELLED);
        assertThat(mvc.get().uri("/actuator/health").exchange()).hasStatus(HttpStatus.OK);
        await().atMost(Duration.ofSeconds(10)).until(() -> failed() > failedBefore);
    }

    private static TicketsHeld held(UUID order) {
        return new TicketsHeld(UUID.randomUUID(), order,
                Instant.now().plus(10, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MILLIS), 300_000L);
    }

    private HttpStatus pay(UUID order) {
        return HttpStatus.valueOf(mvc.post().uri("/orders/" + order + "/pay")
                .header("X-Buyer-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentMethod\":\"tok_ok\"}")
                .exchange().getResponse().getStatus());
    }

    private List<String> messagesFor(UUID order) {
        return received.stream().filter(message -> message.contains(order.toString())).toList();
    }

    private static String message(UUID order, String status) {
        return "{\"orderId\":\"" + order + "\",\"status\":\"" + status + "\"}";
    }

    private double failed() {
        return meters.counter("order.status_push", "outcome", "failed").count();
    }
}
