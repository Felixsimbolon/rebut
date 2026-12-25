package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The cap on open streams, their lifetime, and a queue stream without Redis. Needs no Docker: Redis points at a closed port. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.stream.max-open=2",
        "gateway.stream.lifetime=4s",
        "gateway.stream.heartbeat=200ms",
        "gateway.stream.retry-after=7s"
})
class OrderStreamLimitTests {

    private static final Duration SOON = Duration.ofSeconds(10);
    private static final StubOrders ORDERS = new StubOrders();
    private static final String QUEUE_STREAM = "/events/0b7f7c1e-7f55-4f9e-9a57-2f4f6d1f0a11/queue/me/stream";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        registry.add("gateway.order-url", ORDERS::url);
        registry.add("spring.data.redis.host", () -> "localhost");
        registry.add("spring.data.redis.port", () -> closedPort);
    }

    @AfterAll
    static void stopStub() {
        ORDERS.close();
    }

    @Value("${local.server.port}")
    int port;

    @Autowired
    MeterRegistry meters;

    @Test
    void aboveTheCapTheAnswerIs503AndAPlaceFreesWhenAClientLeaves() {
        String buyer = "buyer-" + UUID.randomUUID();
        UUID order = ORDERS.place(buyer, "HELD");
        String path = "/orders/" + order + "/stream";
        await().atMost(SOON).until(() -> open() == 0);
        double refused = meters.counter("gateway.stream.refused", "kind", "order").count();

        try (SseClient first = SseClient.open(port, path, buyer);
                SseClient second = SseClient.open(port, path, buyer)) {
            assertThat(first.next(SOON)).isNotNull();
            assertThat(second.next(SOON)).isNotNull();
            assertThat(open()).isEqualTo(2);

            try (SseClient third = SseClient.open(port, path, buyer)) {
                assertThat(third.status()).isEqualTo(503);
                assertThat(third.header("Retry-After")).isEqualTo("7");
            }
            assertThat(meters.counter("gateway.stream.refused", "kind", "order").count()).isEqualTo(refused + 1);
            // The cap counts both kinds: a queue stream finds no place either.
            try (SseClient queue = SseClient.open(port, QUEUE_STREAM, buyer)) {
                assertThat(queue.status()).isEqualTo(503);
                assertThat(queue.header("Retry-After")).isEqualTo("7");
            }

            // The gateway notices a client that left when a heartbeat cannot be written.
            first.close();
            await().atMost(Duration.ofSeconds(3)).until(() -> open() == 1);
            try (SseClient replacement = SseClient.open(port, path, buyer)) {
                assertThat(replacement.status()).isEqualTo(200);
            }
        }
    }

    @Test
    void theServerEndsAStreamAfterItsLifetime() {
        String buyer = "buyer-" + UUID.randomUUID();
        UUID order = ORDERS.place(buyer, "HELD");
        await().atMost(SOON).until(() -> open() == 0);

        long started = System.nanoTime();
        try (SseClient stream = SseClient.open(port, "/orders/" + order + "/stream", buyer)) {
            assertThat(stream.next(SOON)).isNotNull();
            assertThat(stream.endedWithin(SOON)).isTrue();
        }

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isBetween(Duration.ofSeconds(4), SOON);
        await().atMost(SOON).until(() -> open() == 0);
    }

    @Test
    void withRedisAwayAQueueStreamIsRefusedLikeThePoll() {
        await().atMost(SOON).until(() -> open() == 0);

        try (SseClient queue = SseClient.open(port, QUEUE_STREAM, "buyer-" + UUID.randomUUID())) {
            assertThat(queue.status()).isEqualTo(503);
            // The waiting room's own wait, not the one for a full instance.
            assertThat(queue.header("Retry-After")).isEqualTo("5");
            assertThat(queue.body()).contains("waiting room");
        }
        assertThat(meters.get("gateway.stream.open").tag("kind", "queue").gauge().value()).isZero();
    }

    private double open() {
        return meters.get("gateway.stream.open").tag("kind", "order").gauge().value();
    }
}
