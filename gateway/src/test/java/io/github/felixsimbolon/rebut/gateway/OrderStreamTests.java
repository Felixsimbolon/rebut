package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The order stream while no published message can arrive: Redis points at a closed port, so every change is one the
 * stream has to find by reading the order again. Needs no Docker.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.stream.heartbeat=200ms",
        "gateway.stream.quiet-reread=1s"
})
class OrderStreamTests {

    private static final Duration SOON = Duration.ofSeconds(10);
    private static final StubOrders ORDERS = new StubOrders();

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

    @Test
    void theCurrentStatusComesFirstAsAnEventThatIsNotBuffered() {
        String buyer = "buyer-" + UUID.randomUUID();
        UUID order = ORDERS.place(buyer, "PENDING");

        try (SseClient stream = SseClient.open(port, "/orders/" + order + "/stream", buyer)) {
            assertThat(stream.status()).isEqualTo(200);
            assertThat(stream.header("Content-Type")).startsWith("text/event-stream");
            assertThat(stream.header("Cache-Control")).isEqualTo("no-store");
            assertThat(stream.next(SOON)).isEqualTo(new SseClient.Event("1", "status",
                    "{\"orderId\":\"" + order + "\",\"status\":\"PENDING\"}"));
            await().atMost(SOON).until(() -> stream.heartbeats() >= 2);
        }
    }

    @Test
    void aDroppedMessageIsFoundByReadingAgainAndTheStreamEndsAfterATerminalStatus() {
        String buyer = "buyer-" + UUID.randomUUID();
        UUID order = ORDERS.place(buyer, "HELD");

        try (SseClient stream = SseClient.open(port, "/orders/" + order + "/stream", buyer)) {
            assertThat(stream.next(SOON).data()).contains("\"HELD\"");

            ORDERS.move(order, "CONFIRMED");

            SseClient.Event confirmed = stream.next(SOON);
            assertThat(confirmed.id()).isEqualTo("2");
            assertThat(confirmed.data()).contains("\"CONFIRMED\"");
            assertThat(stream.endedWithin(SOON)).isTrue();
        }
    }

    @Test
    void anUnchangedStatusIsReadAgainButNotSentAgain() {
        String buyer = "buyer-" + UUID.randomUUID();
        UUID order = ORDERS.place(buyer, "HELD");

        try (SseClient stream = SseClient.open(port, "/orders/" + order + "/stream", buyer)) {
            assertThat(stream.next(SOON)).isNotNull();

            await().atMost(SOON).until(() -> ORDERS.reads(order) >= 3);
            assertThat(stream.next(Duration.ofMillis(200))).isNull();
        }
    }

    @Test
    void anOrderThatHasEndedIsSentOnceAndTheStreamCloses() {
        String buyer = "buyer-" + UUID.randomUUID();
        UUID order = ORDERS.place(buyer, "CANCELLED");

        try (SseClient stream = SseClient.open(port, "/orders/" + order + "/stream", buyer, "Last-Event-ID", "7")) {
            SseClient.Event only = stream.next(SOON);
            assertThat(only.id()).as("ids go on from the client's last one").isEqualTo("8");
            assertThat(only.data()).contains("\"CANCELLED\"");
            assertThat(stream.endedWithin(SOON)).isTrue();
        }
    }

    @Test
    void anotherBuyersOrderIsNotFound() {
        String owner = "owner-" + UUID.randomUUID();
        UUID order = ORDERS.place(owner, "HELD");

        // Naming the owner in the header does not help: the gateway replaces it with the token's subject.
        try (SseClient stream = SseClient.open(port, "/orders/" + order + "/stream", "stranger-" + UUID.randomUUID(),
                "X-Buyer-Id", owner)) {
            assertThat(stream.status()).isEqualTo(404);
            assertThat(stream.header("Content-Type")).startsWith("application/problem+json");
        }
    }

    @Test
    void aStreamNeedsATokenAndAValidOrderId() {
        assertThat(Http.verbatim(port).get("/orders/" + UUID.randomUUID() + "/stream").statusCode()).isEqualTo(401);
        try (SseClient stream = SseClient.open(port, "/orders/not-an-id/stream", "buyer-" + UUID.randomUUID())) {
            assertThat(stream.status()).isEqualTo(400);
        }
    }
}
