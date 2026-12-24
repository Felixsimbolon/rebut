package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.gateway.waitingroom.LotteryDraw;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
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

/** A 500 ms tick and a rate of 2 per second admit one buyer per tick, so the admission ticks show the drawn order. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.waiting-room.tick=500ms",
        "gateway.rate-limit.read.capacity=100000",
        "gateway.rate-limit.read.refill-tokens=100000",
        "gateway.rate-limit.read.refill-period=1s"
})
class WaitingRoomLotteryTests {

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
    Http management;
    String eventId;

    @BeforeEach
    void setUp() {
        client = new RoomClient(port, managementPort, INVENTORY, redis);
        management = new Http(managementPort);
        eventId = client.newEvent(100)[0];
    }

    @Test
    void buyersWhoJoinEarlyWaitInTheLobbyAndAreDrawnInTheOrderTheSeedGives() {
        Instant opensAt = Instant.now().plusSeconds(5);
        open(2, "60s", opensAt);
        List<String> early = buyers("early", 8);
        for (String buyer : early) {
            JsonNode view = RoomClient.json(client.join(eventId, buyer));
            assertThat(view.path("status").asString()).isEqualTo("LOBBY");
            assertThat(view.has("position")).isFalse();
            assertThat(Instant.parse(view.path("opensAt").asString())).isEqualTo(Instant.ofEpochMilli(opensAt.toEpochMilli()));
            assertThat(view.path("pollAfterSeconds").asInt()).isBetween(1, 5);
        }
        assertThat(RoomClient.status(client.join(eventId, early.getFirst()))).isEqualTo("LOBBY");
        assertThat(roomStatus().path("lobby").asInt()).isEqualTo(early.size());
        assertThat(roomStatus().path("drawn").asBoolean()).isFalse();

        await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100))
                .until(() -> roomStatus().path("drawn").asBoolean());
        String late = "late-" + UUID.randomUUID();
        assertThat(RoomClient.status(client.join(eventId, late))).isIn("WAITING", "ADMITTED");
        JsonNode drawn = roomStatus();
        assertThat(drawn.path("lobbySize").asInt()).isEqualTo(early.size());
        assertThat(drawn.path("lobby").asInt()).isZero();
        String seed = drawn.path("drawSeed").asString();
        assertThat(seed).matches("[0-9a-f]{32}");

        List<String> everyone = new ArrayList<>(early);
        everyone.add(late);
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(200))
                .until(() -> redis.keys("wr:token:" + eventId + ":*").size() == everyone.size());
        List<String> admitted = everyone.stream()
                .sorted(Comparator.comparingLong(buyer -> Long.parseLong(
                        (String) redis.opsForHash().get("wr:token:" + eventId + ":" + buyer, "tick"))))
                .toList();
        List<String> expected = new ArrayList<>(LotteryDraw.order(early, seed));
        expected.add(late);
        assertThat(admitted).isEqualTo(expected);

        client.close(eventId);
        assertThat(redis.keys("wr:drawn:" + eventId)).isEmpty();
    }

    @Test
    void theAbandonTimeoutOfALobbyBuyerStartsAtTheDraw() throws Exception {
        Instant opensAt = Instant.now().plusSeconds(6);
        open(2, "2s", opensAt);
        List<String> silent = buyers("silent", 12);
        silent.forEach(buyer -> client.join(eventId, buyer));
        double skippedBefore = meters.counter("gateway.waitingroom.skipped_abandoned").count();

        // Silent for twice the abandon timeout, and still all in the lobby.
        Thread.sleep(Duration.ofSeconds(4));
        assertThat(roomStatus().path("lobby").asInt()).isEqualTo(silent.size());

        await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100))
                .until(() -> roomStatus().path("drawn").asBoolean());
        assertThat(roomStatus().path("lobbySize").asInt()).isEqualTo(silent.size());
        String keeper = "keeper-" + UUID.randomUUID();
        client.join(eventId, keeper);

        ScheduledExecutorService polling = Executors.newSingleThreadScheduledExecutor();
        try {
            polling.scheduleWithFixedDelay(() -> client.me(eventId, keeper), 0, 300, TimeUnit.MILLISECONDS);
            await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(200))
                    .until(() -> "ADMITTED".equals(RoomClient.status(client.me(eventId, keeper))));
        } finally {
            polling.shutdownNow();
        }

        // Two per second for two seconds let a few in; the rest of the lobby stopped polling and was removed.
        long admitted = silent.stream()
                .filter(buyer -> redis.opsForHash().get("wr:token:" + eventId + ":" + buyer, "tick") != null).count();
        assertThat(meters.counter("gateway.waitingroom.skipped_abandoned").count() - skippedBefore)
                .isEqualTo(silent.size() - admitted).isPositive();
        client.close(eventId);
    }

    @Test
    void anOpeningTimeThatIsNotAnInstantIsRefused() {
        HttpResponse<String> response = management.post("/actuator/waitingroom/" + eventId,
                "{\"opensAt\":\"tonight\"}", "Content-Type", "application/json");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("opensAt");
    }

    private void open(int rate, String abandonAfter, Instant opensAt) {
        HttpResponse<String> response = management.post("/actuator/waitingroom/" + eventId,
                "{\"rate\":" + rate + ",\"tokenWindow\":\"60s\",\"abandonAfter\":\"" + abandonAfter
                        + "\",\"opensAt\":\"" + opensAt + "\"}", "Content-Type", "application/json");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }

    private JsonNode roomStatus() {
        return RoomClient.json(management.get("/actuator/waitingroom/" + eventId));
    }

    private static List<String> buyers(String prefix, int count) {
        String run = UUID.randomUUID().toString();
        return IntStream.range(0, count).mapToObj(i -> prefix + "-" + run + "-" + i).toList();
    }
}
