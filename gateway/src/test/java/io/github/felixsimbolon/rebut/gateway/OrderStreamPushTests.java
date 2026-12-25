package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Changes published on Redis, as Order does. The quiet interval keeps its default of 30 s, so an event that arrives
 * sooner came from the message and not from reading the order again.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.rate-limit.read.capacity=3",
        "gateway.rate-limit.read.refill-tokens=1",
        "gateway.rate-limit.read.refill-period=1h"
})
class OrderStreamPushTests {

    private static final Duration SOON = Duration.ofSeconds(10);
    private static final StubOrders ORDERS = new StubOrders();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestInfra.register(registry);
        registry.add("gateway.order-url", ORDERS::url);
    }

    @AfterAll
    static void stopStub() {
        ORDERS.close();
    }

    @Value("${local.server.port}")
    int port;

    @Autowired
    StringRedisTemplate redis;

    @BeforeEach
    void awaitTheSubscription() {
        // PUBLISH answers with the number of subscribers; the gateway ignores this message.
        await().atMost(SOON).until(() -> redis.convertAndSend("order:status", "{}") > 0);
    }

    @Test
    void aPublishedChangeIsForwardedAndOldOrForeignMessagesAreNot() {
        String buyer = "buyer-" + UUID.randomUUID();
        UUID order = ORDERS.place(buyer, "PENDING");

        try (SseClient stream = SseClient.open(port, "/orders/" + order + "/stream", buyer)) {
            assertThat(stream.next(SOON).data()).contains("\"PENDING\"");

            publish(UUID.randomUUID(), "SOLD_OUT");
            publish(order, "PAYING");
            assertThat(stream.next(SOON).data()).contains("\"PAYING\"");

            // A message that arrives late, or twice, tells the client nothing new.
            publish(order, "HELD");
            publish(order, "PAYING");
            assertThat(stream.next(Duration.ofSeconds(1))).isNull();

            publish(order, "CONFIRMED");
            assertThat(stream.next(SOON).data()).contains("\"CONFIRMED\"");
            assertThat(stream.endedWithin(SOON)).isTrue();
        }
        assertThat(ORDERS.reads(order)).as("read on connect only").isEqualTo(1);
    }

    @Test
    void everyStreamOfTheOrderGetsTheChange() {
        String buyer = "buyer-" + UUID.randomUUID();
        UUID order = ORDERS.place(buyer, "HELD");

        try (SseClient phone = SseClient.open(port, "/orders/" + order + "/stream", buyer);
                SseClient laptop = SseClient.open(port, "/orders/" + order + "/stream", buyer)) {
            assertThat(phone.next(SOON)).isNotNull();
            assertThat(laptop.next(SOON)).isNotNull();

            publish(order, "CANCELLED");

            assertThat(phone.next(SOON).data()).contains("\"CANCELLED\"");
            assertThat(laptop.next(SOON).data()).contains("\"CANCELLED\"");
        }
    }

    @Test
    void openingAStreamCostsOneReadFromTheBuyersBucket() {
        String buyer = "buyer-" + UUID.randomUUID();
        UUID order = ORDERS.place(buyer, "CONFIRMED");
        String path = "/orders/" + order + "/stream";

        for (int i = 0; i < 3; i++) {
            try (SseClient stream = SseClient.open(port, path, buyer)) {
                assertThat(stream.status()).isEqualTo(200);
            }
        }
        try (SseClient refused = SseClient.open(port, path, buyer)) {
            assertThat(refused.status()).isEqualTo(429);
            assertThat(refused.header("Retry-After")).isNotNull();
        }
    }

    private void publish(UUID order, String status) {
        redis.convertAndSend("order:status", "{\"orderId\":\"" + order + "\",\"status\":\"" + status + "\"}");
    }
}
