package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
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
import tools.jackson.databind.JsonNode;

/** A 2 second tick and a rate of 1 per second admit two buyers per tick, which makes the order easy to read. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.waiting-room.tick=2s",
        "gateway.rate-limit.read.capacity=100000",
        "gateway.rate-limit.read.refill-tokens=100000",
        "gateway.rate-limit.read.refill-period=1s"
})
class WaitingRoomQueueTests {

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

    @Autowired
    MeterRegistry meters;

    RoomClient client;

    @BeforeEach
    void setUp() {
        client = new RoomClient(port, managementPort, INVENTORY, redis);
    }

    @Test
    void buyersAreAdmittedInJoinOrderAndJoiningTwiceKeepsThePosition() {
        String eventId = client.newEvent(10)[0];
        client.open(eventId, 1, "60s", "120s");
        List<String> buyers = List.of("ann", "bob", "cho", "dee", "eli", "fay").stream()
                .map(name -> name + "-" + UUID.randomUUID()).toList();
        double joinedBefore = meters.counter("gateway.waitingroom.joined").count();

        client.awaitFreshTick(eventId);
        for (int i = 0; i < buyers.size(); i++) {
            JsonNode view = RoomClient.json(client.join(eventId, buyers.get(i)));
            assertThat(view.path("status").asString("")).isEqualTo("WAITING");
            assertThat(view.path("position").asInt()).isEqualTo(i + 1);
            assertThat(view.path("estimatedWaitSeconds").asInt()).isEqualTo(i + 1);
            assertThat(view.path("pollAfterSeconds").asInt()).isBetween(1, 5);
        }
        assertThat(RoomClient.json(client.join(eventId, buyers.get(0))).path("position").asInt()).isEqualTo(1);
        assertThat(RoomClient.json(client.join(eventId, buyers.get(2))).path("position").asInt()).isEqualTo(3);
        assertThat(RoomClient.json(client.me(eventId, buyers.get(5))).path("position").asInt()).isEqualTo(6);
        assertThat(meters.counter("gateway.waitingroom.joined").count() - joinedBefore).isEqualTo(6);

        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(400)).untilAsserted(() -> {
            for (String buyer : buyers) {
                assertThat(RoomClient.status(client.me(eventId, buyer))).isEqualTo("ADMITTED");
            }
        });

        List<Long> ticks = buyers.stream()
                .map(buyer -> Long.parseLong((String) redis.opsForHash().get("wr:token:" + eventId + ":" + buyer, "tick")))
                .toList();
        assertThat(ticks.get(0)).isEqualTo(ticks.get(1));
        assertThat(ticks.get(2)).isEqualTo(ticks.get(3));
        assertThat(ticks.get(4)).isEqualTo(ticks.get(5));
        assertThat(ticks.get(0)).isLessThan(ticks.get(2));
        assertThat(ticks.get(2)).isLessThan(ticks.get(4));

        JsonNode admitted = RoomClient.json(client.me(eventId, buyers.get(0)));
        assertThat(admitted.path("admissionToken").asString("")).isNotBlank();
        assertThat(admitted.path("tokenExpiresAt").asString("")).isNotBlank();
        assertThat(admitted.has("position")).isFalse();
        assertThat(RoomClient.json(client.join(eventId, buyers.get(0))).path("admissionToken").asString(""))
                .isEqualTo(admitted.path("admissionToken").asString(""));

        client.close(eventId);
    }

    @Test
    void aBuyerWhoNeverJoinedIsNotInTheQueueAndAnEventWithoutARoomIsClosed() {
        String eventId = client.newEvent(10)[0];

        assertThat(RoomClient.status(client.me(eventId, "nobody"))).isEqualTo("CLOSED");
        assertThat(RoomClient.status(client.join(eventId, "nobody"))).isEqualTo("CLOSED");

        client.open(eventId, 1, "60s", "120s");
        assertThat(RoomClient.status(client.me(eventId, "nobody-" + UUID.randomUUID()))).isEqualTo("NOT_IN_QUEUE");

        client.close(eventId);
        assertThat(RoomClient.status(client.me(eventId, "nobody"))).isEqualTo("CLOSED");
    }

    @Test
    void badRequestsAreRefusedBeforeTouchingTheRoom() {
        Http publicPort = new Http(port);
        String eventId = client.newEvent(10)[0];

        assertThat(publicPort.post("/events/" + eventId + "/queue", "").statusCode()).isEqualTo(400);
        assertThat(publicPort.get("/events/" + eventId + "/queue/me").statusCode()).isEqualTo(400);
        HttpResponse<String> badEvent = publicPort.post("/events/not-an-id/queue", "", "X-Buyer-Id", "x");
        assertThat(badEvent.statusCode()).isEqualTo(400);
        assertThat(INVENTORY.received()).noneMatch(request -> request.path().contains("/queue"));
    }
}
