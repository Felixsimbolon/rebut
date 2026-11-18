package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What a buyer's client and the admin would do, against one gateway instance. */
final class RoomClient {

    private static final JsonMapper JSON = new JsonMapper();

    private final Http publicPort;
    private final Http management;
    private final StubUpstream inventory;
    private final StringRedisTemplate redis;

    RoomClient(int port, int managementPort, StubUpstream inventory, StringRedisTemplate redis) {
        this.redis = redis;
        this.publicPort = new Http(port);
        this.management = new Http(managementPort);
        this.inventory = inventory;
    }

    /** A new event with one category; both are known to the stub Inventory. Returns {eventId, categoryId}. */
    String[] newEvent(int available) {
        String eventId = UUID.randomUUID().toString();
        String categoryId = UUID.randomUUID().toString();
        inventory.respondTo("/events/" + eventId + "/categories", 200, categoryList(categoryId, available));
        return new String[] {eventId, categoryId};
    }

    static String categoryList(String categoryId, int available) {
        return "[{\"id\":\"" + categoryId + "\",\"name\":\"floor\",\"total\":10,\"available\":" + available
                + ",\"price\":100}]";
    }

    void open(String eventId, int rate, String tokenWindow, String abandonAfter) {
        HttpResponse<String> response = management.post("/actuator/waitingroom/" + eventId,
                "{\"rate\":" + rate + ",\"tokenWindow\":\"" + tokenWindow + "\",\"abandonAfter\":\"" + abandonAfter
                        + "\"}", "Content-Type", "application/json");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }

    void close(String eventId) {
        management.delete("/actuator/waitingroom/" + eventId);
    }

    HttpResponse<String> join(String eventId, String buyerId) {
        return publicPort.post("/events/" + eventId + "/queue", "", "X-Buyer-Id", buyerId);
    }

    HttpResponse<String> me(String eventId, String buyerId) {
        return publicPort.get("/events/" + eventId + "/queue/me", "X-Buyer-Id", buyerId);
    }

    HttpResponse<String> placeOrder(String categoryId, String buyerId, String admissionToken) {
        String body = "{\"categoryId\":\"" + categoryId + "\",\"quantity\":1}";
        if (admissionToken == null) {
            return publicPort.post("/orders", body, "X-Buyer-Id", buyerId, "Idempotency-Key", "key-" + buyerId,
                    "Content-Type", "application/json");
        }
        return publicPort.post("/orders", body, "X-Buyer-Id", buyerId, "Idempotency-Key", "key-" + buyerId,
                "Content-Type", "application/json", "X-Admission-Token", admissionToken);
    }

    static JsonNode json(HttpResponse<String> response) {
        return JSON.readTree(response.body());
    }

    static String status(HttpResponse<String> response) {
        return json(response).path("status").asString("");
    }

    /**
     * Returns just after the room admitted for a new tick, so the next admission is a whole tick away and a test
     * can join several buyers and read their positions before anyone moves.
     */
    void awaitFreshTick(String eventId) {
        Set<String> before = redis.keys("wr:tick:" + eventId + ":*");
        await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(10))
                .until(() -> !before.containsAll(redis.keys("wr:tick:" + eventId + ":*")));
    }
}
