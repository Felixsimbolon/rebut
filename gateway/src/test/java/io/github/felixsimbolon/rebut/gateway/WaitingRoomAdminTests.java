package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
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

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class WaitingRoomAdminTests {

    private static final StubUpstream INVENTORY = new StubUpstream("inventory", false);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestInfra.register(registry);
        registry.add("gateway.inventory-url", INVENTORY::url);
    }

    @AfterAll
    static void stopStub() {
        INVENTORY.close();
    }

    @Value("${local.server.port}")
    int port;

    @Value("${local.management.port}")
    int managementPort;

    @Autowired
    StringRedisTemplate redis;

    Http management;
    Http publicPort;
    String eventId;
    String categoryId;

    @BeforeEach
    void setUp() {
        management = new Http(managementPort);
        publicPort = new Http(port);
        eventId = UUID.randomUUID().toString();
        categoryId = UUID.randomUUID().toString();
        INVENTORY.respondTo("/events/" + eventId + "/categories", 200,
                "[{\"id\":\"" + categoryId + "\",\"name\":\"floor\",\"total\":10,\"available\":10,\"price\":100}]");
    }

    @Test
    void aRoomIsOpenedChangedReadAndClosedOnTheManagementPort() {
        HttpResponse<String> opened = management.post("/actuator/waitingroom/" + eventId,
                "{\"rate\":3,\"tokenWindow\":\"45s\",\"abandonAfter\":\"20s\"}", "Content-Type", "application/json");

        assertThat(opened.statusCode()).isEqualTo(200);
        assertThat(opened.body()).contains("\"open\":true", "\"rate\":3", "\"tokenWindowSeconds\":45.0",
                "\"abandonAfterSeconds\":20.0", "\"queued\":0", "\"admitted\":0");
        assertThat(redis.opsForHash().get("wr:categories", categoryId)).isEqualTo(eventId);
        assertThat(redis.opsForSet().isMember("wr:rooms", eventId)).isTrue();

        HttpResponse<String> changed = management.post("/actuator/waitingroom/" + eventId, "{\"rate\":7}",
                "Content-Type", "application/json");
        assertThat(changed.body()).contains("\"rate\":7", "\"tokenWindowSeconds\":60.0");
        assertThat(management.get("/actuator/waitingroom/" + eventId).body()).contains("\"rate\":7");

        assertThat(management.delete("/actuator/waitingroom/" + eventId).statusCode()).isEqualTo(200);
        assertThat(management.get("/actuator/waitingroom/" + eventId).statusCode()).isEqualTo(404);
        assertThat(redis.opsForHash().get("wr:categories", categoryId)).isNull();
        assertThat(redis.opsForSet().isMember("wr:rooms", eventId)).isFalse();
        assertThat(management.delete("/actuator/waitingroom/" + eventId).statusCode()).isEqualTo(404);
    }

    @Test
    void theAdminEndpointIsNotOnThePublicPort() {
        management.post("/actuator/waitingroom/" + eventId, "{}", "Content-Type", "application/json");
        String path = "/actuator/waitingroom/" + eventId;

        assertThat(publicPort.get(path, "X-Buyer-Id", "admin-snoop").statusCode()).isEqualTo(404);
        assertThat(publicPort.post(path, "{\"rate\":1000}", "X-Buyer-Id", "admin-snoop", "Content-Type",
                "application/json").statusCode()).isEqualTo(404);
        assertThat(publicPort.delete(path, "X-Buyer-Id", "admin-snoop").statusCode()).isEqualTo(404);
        assertThat(management.get(path).body()).contains("\"open\":true");

        management.delete(path);
    }

    @Test
    void theRoomsMetricsAreServedOnTheManagementPort() {
        String metrics = management.get("/actuator/prometheus").body();

        assertThat(metrics).contains("gateway_waitingroom_joined_total", "gateway_waitingroom_admitted_total",
                "gateway_waitingroom_skipped_abandoned_total", "gateway_waitingroom_redis_failures_total",
                "gateway_waitingroom_tokens_rejected_total{", "reason=\"missing\"", "reason=\"invalid\"");
    }

    @Test
    void openingFailsClearlyWhenTheEventIsUnknownHasNoCategoriesOrTheIdIsBad() {
        String unknown = UUID.randomUUID().toString();
        INVENTORY.respondTo("/events/" + unknown + "/categories", 404, "{\"status\":404}");
        String empty = UUID.randomUUID().toString();
        INVENTORY.respondTo("/events/" + empty + "/categories", 200, "[]");

        assertThat(management.post("/actuator/waitingroom/" + unknown, "{}", "Content-Type", "application/json")
                .statusCode()).isEqualTo(404);
        assertThat(management.post("/actuator/waitingroom/" + empty, "{}", "Content-Type", "application/json")
                .statusCode()).isEqualTo(409);
        assertThat(management.post("/actuator/waitingroom/not-an-id", "{}", "Content-Type", "application/json")
                .statusCode()).isEqualTo(400);
        assertThat(management.post("/actuator/waitingroom/" + eventId, "{\"rate\":0}", "Content-Type",
                "application/json").statusCode()).isEqualTo(400);
        assertThat(management.get("/actuator/waitingroom/" + unknown).statusCode()).isEqualTo(404);
    }
}
