package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.ServerSocket;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Redis points at a port nobody listens on from the first moment. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class RedisDownAtStartupTests {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        registry.add("gateway.order-url", TestInfra.ORDER::url);
        registry.add("gateway.inventory-url", TestInfra.INVENTORY::url);
        registry.add("spring.data.redis.host", () -> "localhost");
        registry.add("spring.data.redis.port", () -> closedPort);
    }

    @Value("${local.server.port}")
    int port;

    @Value("${local.management.port}")
    int managementPort;

    @Autowired
    MeterRegistry meters;

    @Test
    void theGatewayStartsAndServesRequestsUnlimited() {
        Http http = new Http(port);

        assertThat(new Http(managementPort).get("/actuator/health").statusCode()).isEqualTo(200);
        for (int i = 0; i < 30; i++) {
            assertThat(http.get("/orders/abc", "X-Buyer-Id", "no-redis").statusCode()).isEqualTo(200);
        }
        assertThat(meters.counter("gateway.ratelimit.failopen").count()).isEqualTo(30);
    }
}
