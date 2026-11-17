package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The service answers in time but does not finish its body; the 1 second read timeout cuts it off. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "spring.http.clients.read-timeout=1s"
})
class UpstreamBodyFailureTests {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestInfra.register(registry);
    }

    @Value("${local.server.port}")
    int port;

    Http http;

    @BeforeEach
    void setUp() {
        http = new Http(port);
        TestInfra.INVENTORY.reset();
    }

    @Test
    void aBodyThatStallsAfterTheHeadersIsGatewayTimeoutAndNotRetried() {
        long start = System.nanoTime();
        HttpResponse<String> response = get("/events/e1/stall-after-headers/5000");
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertThat(response.statusCode()).isEqualTo(504);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/problem+json");
        assertThat(response.body()).contains("\"status\":504");
        assertThat(took).isBetween(Duration.ofMillis(900), Duration.ofSeconds(4));
        assertThat(TestInfra.INVENTORY.received()).hasSize(1);
    }

    @Test
    void aBodyCutOffByTheServiceIsBadGatewayAndNotRetried() {
        HttpResponse<String> response = get("/events/e1/stall-after-headers/0");

        assertThat(response.statusCode()).isEqualTo(502);
        assertThat(response.body()).contains("\"status\":502");
        assertThat(TestInfra.INVENTORY.received()).hasSize(1);
    }

    @Test
    void aBodyAlreadyPartlySentToTheBuyerEndsInADroppedConnectionNotAFullAnswer() {
        assertThatThrownBy(() -> get("/events/e1/stall-after-20k/5000")).isInstanceOf(IllegalStateException.class);
        assertThat(TestInfra.INVENTORY.received()).hasSize(1);
    }

    @Test
    void theGatewayKeepsServingAfterABrokenAnswer() {
        get("/events/e1/stall-after-headers/0");

        assertThat(get("/events/e1/categories").statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> get(String path) {
        return http.get(path, "X-Buyer-Id", "body-" + UUID.randomUUID());
    }
}
