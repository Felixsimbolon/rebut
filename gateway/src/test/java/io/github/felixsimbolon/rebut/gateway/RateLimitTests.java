package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Small buckets so the tests stay short: write holds 3 and gets one back per second, read the same. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.rate-limit.write.capacity=3",
        "gateway.rate-limit.write.refill-tokens=3",
        "gateway.rate-limit.write.refill-period=3s",
        "gateway.rate-limit.read.capacity=3",
        "gateway.rate-limit.read.refill-tokens=1",
        "gateway.rate-limit.read.refill-period=1s"
})
class RateLimitTests {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestInfra.register(registry);
    }

    @Value("${local.server.port}")
    int port;

    @Autowired
    MeterRegistry meters;

    Http http;

    @BeforeEach
    void setUp() {
        http = new Http(port);
        TestInfra.ORDER.reset();
        TestInfra.INVENTORY.reset();
    }

    private HttpResponse<String> placeOrder(String buyer) {
        return http.post("/orders", "{}", "X-Buyer-Id", buyer, "Idempotency-Key", UUID.randomUUID().toString(),
                "Content-Type", "application/json");
    }

    @Test
    void aBuyerOverTheWriteLimitGetsTooManyRequestsAndOnlyAllowedOnesReachOrder() {
        String buyer = "hammer-" + UUID.randomUUID();
        double limitedBefore = limitedCount("write");

        for (int i = 0; i < 3; i++) {
            assertThat(placeOrder(buyer).statusCode()).isEqualTo(202);
        }
        HttpResponse<String> limited = placeOrder(buyer);

        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(Long.parseLong(limited.headers().firstValue("Retry-After").orElseThrow())).isGreaterThanOrEqualTo(1);
        assertThat(TestInfra.ORDER.received()).hasSize(3);
        assertThat(limitedCount("write")).isEqualTo(limitedBefore + 1);
    }

    @Test
    void anotherBuyerIsStillAllowedWhileOneIsLimited() {
        String hammer = "hammer-" + UUID.randomUUID();
        String other = "calm-" + UUID.randomUUID();
        for (int i = 0; i < 3; i++) {
            placeOrder(hammer);
        }
        assertThat(placeOrder(hammer).statusCode()).isEqualTo(429);

        assertThat(placeOrder(other).statusCode()).isEqualTo(202);
    }

    @Test
    void theWriteLimitAlsoCoversPayAndLeavesReadsAlone() {
        String buyer = "payer-" + UUID.randomUUID();
        for (int i = 0; i < 3; i++) {
            HttpResponse<String> pay = http.post("/orders/abc/pay", "{}", "X-Buyer-Id", buyer,
                    "Content-Type", "application/json");
            assertThat(pay.statusCode()).isEqualTo(200);
        }

        assertThat(http.post("/orders/abc/pay", "{}", "X-Buyer-Id", buyer, "Content-Type", "application/json")
                .statusCode()).isEqualTo(429);
        assertThat(placeOrder(buyer).statusCode()).isEqualTo(429);
        assertThat(http.get("/orders/abc", "X-Buyer-Id", buyer).statusCode()).isEqualTo(200);
    }

    @Test
    void cancelSharesTheWriteBucketAndListingTheOrdersTheReadBucket() {
        String buyer = "canceller-" + UUID.randomUUID();
        for (int i = 0; i < 3; i++) {
            assertThat(http.post("/orders/abc/cancel", "", "X-Buyer-Id", buyer).statusCode()).isEqualTo(200);
        }

        assertThat(http.post("/orders/abc/cancel", "", "X-Buyer-Id", buyer).statusCode()).isEqualTo(429);
        assertThat(placeOrder(buyer).statusCode()).isEqualTo(429);
        assertThat(http.get("/orders", "X-Buyer-Id", buyer).statusCode()).isEqualTo(200);
        assertThat(http.get("/events", "X-Buyer-Id", buyer).statusCode()).isEqualTo(200);
    }

    @Test
    void payingAndReadingByPaymentCodeUseTheWriteAndReadBuckets() {
        String buyer = "coder-" + UUID.randomUUID();
        for (int i = 0; i < 3; i++) {
            assertThat(http.post("/payments/1234567890123456/pay", "{}", "X-Buyer-Id", buyer,
                    "Idempotency-Key", "k" + i, "Content-Type", "application/json").statusCode()).isEqualTo(200);
        }

        assertThat(http.post("/payments/1234567890123456/pay", "{}", "X-Buyer-Id", buyer,
                "Idempotency-Key", "k3", "Content-Type", "application/json").statusCode()).isEqualTo(429);
        assertThat(http.get("/payments/1234567890123456", "X-Buyer-Id", buyer).statusCode()).isEqualTo(200);

        String reader = "code-reader-" + UUID.randomUUID();
        for (int i = 0; i < 3; i++) {
            assertThat(http.get("/payments/1234567890123456", "X-Buyer-Id", reader).statusCode()).isEqualTo(200);
        }
        assertThat(http.get("/payments/1234567890123456", "X-Buyer-Id", reader).statusCode()).isEqualTo(429);
        assertThat(http.post("/payments/1234567890123456/pay", "{}", "X-Buyer-Id", reader,
                "Idempotency-Key", "k", "Content-Type", "application/json").statusCode()).isEqualTo(200);
    }

    @Test
    void aPaymentCodeCallWithoutABuyerIdIsRefusedBeforeReachingOrder() {
        assertThat(http.get("/payments/1234567890123456").statusCode()).isEqualTo(400);
        assertThat(http.post("/payments/1234567890123456/pay", "{}", "Idempotency-Key", "k",
                "Content-Type", "application/json").statusCode()).isEqualTo(400);
        assertThat(TestInfra.ORDER.received()).isEmpty();
    }

    @Test
    void listingOrdersAndEventsShareTheReadBucket() {
        String buyer = "lister-" + UUID.randomUUID();
        assertThat(http.get("/orders", "X-Buyer-Id", buyer).statusCode()).isEqualTo(200);
        assertThat(http.get("/events", "X-Buyer-Id", buyer).statusCode()).isEqualTo(200);
        assertThat(http.get("/orders", "X-Buyer-Id", buyer).statusCode()).isEqualTo(200);

        assertThat(http.get("/events", "X-Buyer-Id", buyer).statusCode()).isEqualTo(429);
        assertThat(http.post("/orders/abc/cancel", "", "X-Buyer-Id", buyer).statusCode()).isEqualTo(200);
    }

    @Test
    void readingOneEventSharesTheReadBucketWithTheListings() {
        String buyer = "event-reader-" + UUID.randomUUID();
        assertThat(http.get("/events/e1", "X-Buyer-Id", buyer).statusCode()).isEqualTo(200);
        assertThat(http.get("/events", "X-Buyer-Id", buyer).statusCode()).isEqualTo(200);
        assertThat(http.get("/events/e1", "X-Buyer-Id", buyer).statusCode()).isEqualTo(200);

        assertThat(http.get("/events/e1", "X-Buyer-Id", buyer).statusCode()).isEqualTo(429);
        assertThat(http.get("/orders", "X-Buyer-Id", buyer).statusCode()).isEqualTo(429);
        assertThat(http.post("/orders/abc/cancel", "", "X-Buyer-Id", buyer).statusCode()).isEqualTo(200);
    }

    @Test
    void aBuyerIsAllowedAgainAfterTheBucketRefills() {
        String buyer = "refill-" + UUID.randomUUID();
        for (int i = 0; i < 3; i++) {
            placeOrder(buyer);
        }
        assertThat(placeOrder(buyer).statusCode()).isEqualTo(429);

        await().atMost(5, TimeUnit.SECONDS).pollInterval(Duration.ofMillis(250))
                .untilAsserted(() -> assertThat(placeOrder(buyer).statusCode()).isEqualTo(202));
    }

    @Test
    void pollingOnceASecondIsNeverLimited() throws InterruptedException {
        String buyer = "poller-" + UUID.randomUUID();

        for (int i = 0; i < 6; i++) {
            assertThat(http.get("/orders/abc", "X-Buyer-Id", buyer).statusCode()).isEqualTo(200);
            Thread.sleep(1000);
        }
    }

    @Test
    void aRoutedRequestWithoutABuyerIdIsRefusedBeforeReachingAService() {
        assertThat(http.get("/orders/abc").statusCode()).isEqualTo(400);
        assertThat(http.get("/events/e1/categories").statusCode()).isEqualTo(400);
        assertThat(http.post("/orders", "{}", "Content-Type", "application/json", "Idempotency-Key", "k")
                .statusCode()).isEqualTo(400);
        assertThat(http.post("/orders/abc/pay", "{}", "Content-Type", "application/json").statusCode())
                .isEqualTo(400);

        assertThat(TestInfra.ORDER.received()).isEmpty();
        assertThat(TestInfra.INVENTORY.received()).isEmpty();
    }

    private double limitedCount(String bucket) {
        return meters.counter("gateway.ratelimit.decisions", "bucket", bucket, "outcome", "limited").count();
    }
}
