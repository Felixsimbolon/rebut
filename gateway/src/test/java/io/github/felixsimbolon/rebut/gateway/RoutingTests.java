package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class RoutingTests {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestInfra.register(registry);
    }

    @Value("${local.server.port}")
    int port;

    @Value("${local.management.port}")
    int managementPort;

    Http http;

    @BeforeEach
    void setUp() {
        http = new Http(port);
        TestInfra.ORDER.reset();
        TestInfra.INVENTORY.reset();
    }

    @Test
    void placingAnOrderReachesOrderWithHeadersIntactAndLocationPassesThrough() {
        HttpResponse<String> response = http.post("/orders", "{\"quantity\":2}",
                "X-Buyer-Id", "route-alice", "Idempotency-Key", "key-1", "Content-Type", "application/json");

        assertThat(response.statusCode()).isEqualTo(202);
        assertThat(response.headers().firstValue("Location")).contains("/orders/stub-order");
        assertThat(TestInfra.INVENTORY.received()).isEmpty();
        assertThat(TestInfra.ORDER.received()).singleElement().satisfies(request -> {
            assertThat(request.method()).isEqualTo("POST");
            assertThat(request.path()).isEqualTo("/orders");
            assertThat(request.headers()).containsEntry("X-Buyer-Id", "route-alice")
                    .containsEntry("Idempotency-Key", "key-1")
                    .containsEntry("Content-Type", "application/json");
            assertThat(request.body()).isEqualTo("{\"quantity\":2}");
        });

        HttpResponse<String> followed = http.get(response.headers().firstValue("Location").orElseThrow(),
                "X-Buyer-Id", "route-alice");
        assertThat(followed.statusCode()).isEqualTo(200);
        assertThat(TestInfra.ORDER.received()).last().satisfies(request -> {
            assertThat(request.method()).isEqualTo("GET");
            assertThat(request.path()).isEqualTo("/orders/stub-order");
        });
    }

    @Test
    void readingAnOrderReachesOrder() {
        HttpResponse<String> response = http.get("/orders/abc", "X-Buyer-Id", "route-bob");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("order");
        assertThat(TestInfra.ORDER.received()).singleElement().satisfies(request -> {
            assertThat(request.path()).isEqualTo("/orders/abc");
            assertThat(request.headers()).containsEntry("X-Buyer-Id", "route-bob");
        });
    }

    @Test
    void payingReachesOrder() {
        HttpResponse<String> response = http.post("/orders/abc/pay", "{\"paymentMethod\":\"tok_ok\"}",
                "X-Buyer-Id", "route-carol", "Content-Type", "application/json");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(TestInfra.ORDER.received()).singleElement().satisfies(request -> {
            assertThat(request.method()).isEqualTo("POST");
            assertThat(request.path()).isEqualTo("/orders/abc/pay");
            assertThat(request.body()).isEqualTo("{\"paymentMethod\":\"tok_ok\"}");
        });
    }

    @Test
    void readingAPaymentCodeReachesOrder() {
        HttpResponse<String> response = http.get("/payments/1234567890123456", "X-Buyer-Id", "route-pat");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(TestInfra.INVENTORY.received()).isEmpty();
        assertThat(TestInfra.ORDER.received()).singleElement().satisfies(request -> {
            assertThat(request.method()).isEqualTo("GET");
            assertThat(request.path()).isEqualTo("/payments/1234567890123456");
        });
    }

    @Test
    void payingByCodeReachesOrderWithTheKeyAndBodyIntact() {
        HttpResponse<String> response = http.post("/payments/1234567890123456/pay", "{\"card\":\"tok_ok\"}",
                "X-Buyer-Id", "route-quinn", "Idempotency-Key", "pay-key-1", "Content-Type", "application/json");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(TestInfra.INVENTORY.received()).isEmpty();
        assertThat(TestInfra.ORDER.received()).singleElement().satisfies(request -> {
            assertThat(request.method()).isEqualTo("POST");
            assertThat(request.path()).isEqualTo("/payments/1234567890123456/pay");
            assertThat(request.headers()).containsEntry("Idempotency-Key", "pay-key-1");
            assertThat(request.body()).isEqualTo("{\"card\":\"tok_ok\"}");
        });
    }

    @Test
    void listingTheBuyersOrdersReachesOrderWithTheBuyerId() {
        HttpResponse<String> response = http.get("/orders", "X-Buyer-Id", "route-gina");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(TestInfra.INVENTORY.received()).isEmpty();
        assertThat(TestInfra.ORDER.received()).singleElement().satisfies(request -> {
            assertThat(request.method()).isEqualTo("GET");
            assertThat(request.path()).isEqualTo("/orders");
            assertThat(request.headers()).containsEntry("X-Buyer-Id", "route-gina");
        });
    }

    @Test
    void cancellingReachesOrder() {
        HttpResponse<String> response = http.post("/orders/abc/cancel", "", "X-Buyer-Id", "route-hank");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(TestInfra.INVENTORY.received()).isEmpty();
        assertThat(TestInfra.ORDER.received()).singleElement().satisfies(request -> {
            assertThat(request.method()).isEqualTo("POST");
            assertThat(request.path()).isEqualTo("/orders/abc/cancel");
            assertThat(request.headers()).containsEntry("X-Buyer-Id", "route-hank");
        });
    }

    @Test
    void listingEventsReachesInventory() {
        HttpResponse<String> response = http.get("/events", "X-Buyer-Id", "route-ivy");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(TestInfra.ORDER.received()).isEmpty();
        assertThat(TestInfra.INVENTORY.received()).singleElement()
                .satisfies(request -> assertThat(request.path()).isEqualTo("/events"));
    }

    @Test
    void readingOneEventReachesInventory() {
        HttpResponse<String> response = http.get("/events/e1", "X-Buyer-Id", "route-jo");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("inventory");
        assertThat(TestInfra.ORDER.received()).isEmpty();
        assertThat(TestInfra.INVENTORY.received()).singleElement().satisfies(request -> {
            assertThat(request.method()).isEqualTo("GET");
            assertThat(request.path()).isEqualTo("/events/e1");
        });
    }

    @Test
    void eventsReachInventory() {
        HttpResponse<String> response = http.get("/events/e1/categories", "X-Buyer-Id", "route-dave");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("inventory");
        assertThat(TestInfra.ORDER.received()).isEmpty();
        assertThat(TestInfra.INVENTORY.received()).singleElement()
                .satisfies(request -> assertThat(request.path()).isEqualTo("/events/e1/categories"));
    }

    @Test
    void anythingNotListedIsNotFoundAndNeverForwarded() {
        assertThat(http.post("/admin/events", "{}", "X-Buyer-Id", "route-eve", "Content-Type", "application/json")
                .statusCode()).isEqualTo(404);
        assertThat(http.get("/admin/events", "X-Buyer-Id", "route-eve").statusCode()).isEqualTo(404);
        assertThat(http.get("/orders/abc/cancel", "X-Buyer-Id", "route-eve").statusCode()).isIn(404, 405);
        assertThat(http.get("/payments/1234567890123456/pay", "X-Buyer-Id", "route-eve").statusCode()).isIn(404, 405);
        assertThat(http.post("/payments/1234567890123456", "{}", "X-Buyer-Id", "route-eve",
                "Content-Type", "application/json").statusCode()).isIn(404, 405);
        assertThat(http.post("/events", "{}", "X-Buyer-Id", "route-eve", "Content-Type", "application/json")
                .statusCode()).isIn(404, 405);

        assertThat(TestInfra.ORDER.received()).isEmpty();
        assertThat(TestInfra.INVENTORY.received()).isEmpty();
    }

    @Test
    void actuatorIsNotOnThePublicPort() {
        assertThat(http.get("/actuator").statusCode()).isEqualTo(404);
        assertThat(http.get("/actuator/health").statusCode()).isEqualTo(404);
        assertThat(http.get("/actuator/prometheus").statusCode()).isEqualTo(404);
        assertThat(http.get("/actuator/health", "X-Buyer-Id", "route-eve").statusCode()).isEqualTo(404);
        assertThat(http.get("/actuator/metrics", "X-Buyer-Id", "route-eve").statusCode()).isEqualTo(404);
    }

    @Test
    void healthAndMetricsAreServedOnTheManagementPort() {
        Http management = new Http(managementPort);

        assertThat(management.get("/actuator/health").statusCode()).isEqualTo(200);
        HttpResponse<String> prometheus = management.get("/actuator/prometheus");
        assertThat(prometheus.statusCode()).isEqualTo(200);
        assertThat(prometheus.body()).contains("gateway_ratelimit_failopen_total");
    }
}
