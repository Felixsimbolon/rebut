package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.waiting-room.tick=300ms",
        "gateway.rate-limit.read.capacity=100000",
        "gateway.rate-limit.read.refill-tokens=100000",
        "gateway.rate-limit.read.refill-period=1s",
        "gateway.rate-limit.write.capacity=100000",
        "gateway.rate-limit.write.refill-tokens=100000",
        "gateway.rate-limit.write.refill-period=1s"
})
class WaitingRoomOrderTests {

    private static final StubUpstream INVENTORY = new StubUpstream("inventory", false);
    private static final StubUpstream ORDER = new StubUpstream("order", false);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestInfra.register(registry);
        registry.add("gateway.inventory-url", INVENTORY::url);
        registry.add("gateway.order-url", ORDER::url);
    }

    @AfterAll
    static void stopStubs() {
        INVENTORY.close();
        ORDER.close();
    }

    @Value("${local.server.port}")
    int port;

    @Value("${local.management.port}")
    int managementPort;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    MeterRegistry meters;

    RoomClient client;
    String eventId;
    String categoryId;

    @BeforeEach
    void setUp() {
        client = new RoomClient(port, managementPort, INVENTORY, redis);
        String[] ids = client.newEvent(10);
        eventId = ids[0];
        categoryId = ids[1];
        ORDER.reset();
    }

    @AfterEach
    void closeRoom() {
        client.close(eventId);
    }

    private String admittedToken(String buyer) {
        client.join(eventId, buyer);
        await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(100))
                .until(() -> "ADMITTED".equals(RoomClient.status(client.me(eventId, buyer))));
        return RoomClient.json(client.me(eventId, buyer)).path("admissionToken").asString("");
    }

    @Test
    void anOrderWithoutATokenIsRefusedAndNeverReachesOrder() {
        client.open(eventId, 10, "60s", "60s");
        double before = meters.counter("gateway.waitingroom.tokens_rejected", "reason", "missing").count();

        HttpResponse<String> response = client.placeOrder(categoryId, "buyer-" + UUID.randomUUID(), null);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.headers().firstValue("Content-Type").orElse("")).contains("application/problem+json");
        assertThat(ORDER.received()).isEmpty();
        assertThat(meters.counter("gateway.waitingroom.tokens_rejected", "reason", "missing").count() - before)
                .isEqualTo(1);
    }

    @Test
    void anotherBuyersTokenIsRefused() {
        client.open(eventId, 10, "60s", "60s");
        String owner = "owner-" + UUID.randomUUID();
        String thief = "thief-" + UUID.randomUUID();
        String ownersToken = admittedToken(owner);
        double before = meters.counter("gateway.waitingroom.tokens_rejected", "reason", "invalid").count();

        assertThat(client.placeOrder(categoryId, thief, ownersToken).statusCode()).isEqualTo(403);
        assertThat(client.placeOrder(categoryId, owner, "not-the-token").statusCode()).isEqualTo(403);

        assertThat(ORDER.received()).isEmpty();
        assertThat(meters.counter("gateway.waitingroom.tokens_rejected", "reason", "invalid").count() - before)
                .isEqualTo(2);
    }

    @Test
    void aValidTokenPassesWithTheBodyIntactAndWorksAgainForARetry() {
        client.open(eventId, 10, "60s", "60s");
        String buyer = "buyer-" + UUID.randomUUID();
        String token = admittedToken(buyer);
        String body = "{ \"categoryId\" : \"" + categoryId + "\",\n  \"quantity\" : 2, \"note\" : \"café\" }";

        for (int attempt = 1; attempt <= 2; attempt++) {
            HttpResponse<String> response = new Http(port).post("/orders", body, "X-Buyer-Id", buyer,
                    "Idempotency-Key", "same-key", "Content-Type", "application/json", "X-Admission-Token", token);
            assertThat(response.statusCode()).isEqualTo(202);
            assertThat(ORDER.received()).hasSize(attempt);
        }

        assertThat(ORDER.received()).allSatisfy(request -> {
            assertThat(request.path()).isEqualTo("/orders");
            assertThat(request.body()).isEqualTo(body);
            assertThat(request.headers()).containsEntry("Idempotency-Key", "same-key")
                    .containsEntry("Content-Type", "application/json")
                    .containsEntry("X-Buyer-Id", buyer);
        });
    }

    @Test
    void anExpiredTokenIsRefusedAndTheSlotIsLostSoTheBuyerRejoinsAtTheBack() {
        client.open(eventId, 10, "1500ms", "60s");
        String buyer = "late-" + UUID.randomUUID();
        String token = admittedToken(buyer);
        assertThat(client.placeOrder(categoryId, buyer, token).statusCode()).isEqualTo(202);

        await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(200))
                .until(() -> "NOT_IN_QUEUE".equals(RoomClient.status(client.me(eventId, buyer))));

        assertThat(client.placeOrder(categoryId, buyer, token).statusCode()).isEqualTo(403);
        assertThat(ORDER.received()).hasSize(1);
        assertThat(RoomClient.status(client.join(eventId, buyer))).isEqualTo("WAITING");
    }

    @Test
    void categoriesWithoutARoomAndClosedRoomsNeedNoToken() {
        client.open(eventId, 10, "60s", "60s");
        String otherCategory = UUID.randomUUID().toString();

        assertThat(client.placeOrder(otherCategory, "free-1", null).statusCode()).isEqualTo(202);

        client.close(eventId);
        assertThat(client.placeOrder(categoryId, "free-2", null).statusCode()).isEqualTo(202);
        assertThat(ORDER.received()).hasSize(2);
    }

    @Test
    void payingReadingAndBodiesThatAreNotOrdersAreNotChecked() {
        client.open(eventId, 10, "60s", "60s");
        Http http = new Http(port);

        assertThat(http.post("/orders/abc/pay", "{\"paymentMethod\":\"tok\",\"categoryId\":\"" + categoryId + "\"}",
                "X-Buyer-Id", "payer", "Content-Type", "application/json").statusCode()).isEqualTo(200);
        assertThat(http.get("/orders/abc", "X-Buyer-Id", "reader").statusCode()).isEqualTo(200);
        assertThat(http.post("/orders", "not json at all", "X-Buyer-Id", "garbled", "Content-Type",
                "application/json").statusCode()).isEqualTo(202);
        assertThat(http.post("/orders", "{\"categoryId\":42}", "X-Buyer-Id", "garbled", "Content-Type",
                "application/json").statusCode()).isEqualTo(202);
        assertThat(ORDER.received()).hasSize(4);
    }

    @Test
    void aBodyLargerThanTheLimitIsRefusedWhileARoomIsOpen() {
        client.open(eventId, 10, "60s", "60s");
        String huge = "{\"categoryId\":\"" + categoryId + "\",\"pad\":\"" + "x".repeat(20_000) + "\"}";

        HttpResponse<String> response = new Http(port).post("/orders", huge, "X-Buyer-Id", "big", "Content-Type",
                "application/json");

        assertThat(response.statusCode()).isEqualTo(413);
        assertThat(ORDER.received()).isEmpty();
    }
}
