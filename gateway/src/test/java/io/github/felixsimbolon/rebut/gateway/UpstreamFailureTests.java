package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;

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

/** Order points at a closed port and Inventory at a server that accepts requests and never answers. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "spring.http.clients.read-timeout=1s"
})
class UpstreamFailureTests {

    private static final StubUpstream SILENT = new StubUpstream("silent", true);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        registry.add("gateway.order-url", () -> "http://127.0.0.1:" + closedPort);
        registry.add("gateway.inventory-url", SILENT::url);
        registry.add("spring.data.redis.host", TestInfra.REDIS::getHost);
        registry.add("spring.data.redis.port", () -> TestInfra.REDIS.getMappedPort(6379));
    }

    @AfterAll
    static void stopSilent() {
        SILENT.close();
    }

    @Value("${local.server.port}")
    int port;

    @Test
    void aDeadUpstreamIsServiceUnavailable() {
        Http http = new Http(port);
        String buyer = "dead-" + UUID.randomUUID();

        assertThat(http.get("/orders/abc", "X-Buyer-Id", buyer).statusCode()).isEqualTo(503);
        assertThat(http.post("/orders", "{}", "X-Buyer-Id", buyer, "Idempotency-Key", "k",
                "Content-Type", "application/json").statusCode()).isEqualTo(503);
    }

    @Test
    void anUpstreamThatDoesNotAnswerInTimeIsGatewayTimeoutAndIsAskedOnlyOnce() {
        Http http = new Http(port);
        SILENT.reset();

        long start = System.nanoTime();
        int status = http.get("/events/e1/categories", "X-Buyer-Id", "slow-" + UUID.randomUUID()).statusCode();
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertThat(status).isEqualTo(504);
        assertThat(took).isBetween(Duration.ofMillis(900), Duration.ofSeconds(10));
        assertThat(SILENT.received()).hasSize(1);
    }
}
