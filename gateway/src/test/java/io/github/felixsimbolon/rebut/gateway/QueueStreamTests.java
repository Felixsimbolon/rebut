package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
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
import tools.jackson.databind.json.JsonMapper;

/** The queue on an open stream. A tick is 500 ms, so a rate of 1 or 2 lets one buyer in per tick. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.waiting-room.tick=500ms",
        "gateway.waiting-room.sold-out-check-interval=1s",
        "gateway.rate-limit.read.capacity=100000",
        "gateway.rate-limit.read.refill-tokens=100000",
        "gateway.rate-limit.read.refill-period=1s"
})
class QueueStreamTests {

    private static final Duration SOON = Duration.ofSeconds(15);
    private static final JsonMapper JSON = new JsonMapper();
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

    RoomClient client;
    String eventId;

    @BeforeEach
    void setUp() {
        client = new RoomClient(port, managementPort, INVENTORY, redis);
        eventId = client.newEvent(100)[0];
    }

    @Test
    void theStreamSendsThePlaceThenEachChangeAndEndsWithTheToken() {
        client.open(eventId, 2, "60s", "60s");
        List<String> buyers = join(5);
        String last = buyers.getLast();

        try (SseClient stream = open(eventId, last)) {
            assertThat(stream.status()).isEqualTo(200);
            assertThat(stream.header("Content-Type")).startsWith("text/event-stream");
            List<Long> positions = new ArrayList<>();
            JsonNode view = next(stream);
            while (view.path("status").asString().equals("WAITING")) {
                positions.add(view.path("position").asLong());
                view = next(stream);
            }
            assertThat(positions).isNotEmpty().isSortedAccordingTo((a, b) -> Long.compare(b, a)).doesNotHaveDuplicates();
            assertThat(view.path("status").asString()).isEqualTo("ADMITTED");
            assertThat(view.path("admissionToken").asString())
                    .isEqualTo(redis.opsForHash().get("wr:token:" + eventId + ":" + last, "token"));
            assertThat(stream.endedWithin(SOON)).isTrue();
        } finally {
            client.close(eventId);
        }
    }

    @Test
    void anOpenStreamKeepsThePlaceAsPollingDoes() {
        // A buyer is dropped after 2 s without being seen; the eighth in line waits twice that.
        client.open(eventId, 1, "60s", "2s");
        client.awaitFreshTick(eventId);
        List<String> buyers = join(9);
        String silent = buyers.removeLast();
        List<SseClient> streams = new ArrayList<>();
        long joined = System.nanoTime();
        try {
            buyers.forEach(buyer -> streams.add(open(eventId, buyer)));

            JsonNode view = next(streams.getLast());
            while (view.path("status").asString().equals("WAITING")) {
                view = next(streams.getLast());
            }
            assertThat(view.path("status").asString()).isEqualTo("ADMITTED");
            assertThat(Duration.ofNanos(System.nanoTime() - joined)).isGreaterThan(Duration.ofSeconds(2));
            // The buyer who only joined is gone by then.
            assertThat(RoomClient.status(client.me(eventId, silent))).isEqualTo("NOT_IN_QUEUE");
        } finally {
            streams.forEach(SseClient::close);
            client.close(eventId);
        }
    }

    @Test
    void soldOutIsPushedAndEndsTheStream() {
        eventId = client.newEvent(0)[0];
        client.open(eventId, 1, "60s", "60s");
        String last = join(30).getLast();

        try (SseClient stream = open(eventId, last)) {
            JsonNode view = next(stream);
            while (view.path("status").asString().equals("WAITING")) {
                view = next(stream);
            }
            assertThat(view.path("status").asString()).isEqualTo("SOLD_OUT");
            assertThat(stream.endedWithin(SOON)).isTrue();
            assertThat(redis.opsForZSet().score("wr:queue:" + eventId, last)).isNull();
        } finally {
            client.close(eventId);
        }
    }

    @Test
    void closingTheRoomIsPushed() {
        client.open(eventId, 1, "60s", "60s");
        String last = join(30).getLast();

        try (SseClient stream = open(eventId, last)) {
            assertThat(next(stream).path("status").asString()).isEqualTo("WAITING");

            client.close(eventId);

            JsonNode view = next(stream);
            while (view.path("status").asString().equals("WAITING")) {
                view = next(stream);
            }
            assertThat(view.path("status").asString()).isEqualTo("CLOSED");
            assertThat(stream.endedWithin(SOON)).isTrue();
        }
    }

    @Test
    void aLobbyStreamShowsTheCommitmentAndThenTheDraw() {
        Instant opensAt = Instant.now().plusSeconds(4);
        HttpResponse<String> opened = new Http(managementPort).post("/actuator/waitingroom/" + eventId,
                "{\"rate\":1,\"tokenWindow\":\"60s\",\"abandonAfter\":\"60s\",\"opensAt\":\"" + opensAt + "\"}",
                "Content-Type", "application/json");
        assertThat(opened.statusCode()).as(opened.body()).isEqualTo(200);
        String buyer = join(1).getFirst();

        try (SseClient stream = open(eventId, buyer)) {
            JsonNode lobby = next(stream);
            assertThat(lobby.path("status").asString()).isEqualTo("LOBBY");
            assertThat(Instant.parse(lobby.path("opensAt").asString()))
                    .isEqualTo(Instant.ofEpochMilli(opensAt.toEpochMilli()));
            assertThat(lobby.path("drawCommitment").asString()).matches("[0-9a-f]{64}");
            assertThat(lobby.has("drawSeed")).isFalse();

            JsonNode drawn = next(stream);
            while (drawn.path("status").asString().equals("LOBBY")) {
                drawn = next(stream);
            }
            assertThat(drawn.path("status").asString()).isIn("WAITING", "ADMITTED");
            assertThat(drawn.path("drawSeed").asString()).matches("[0-9a-f]{32}");
            assertThat(drawn.path("drawCommitment").asString()).isEqualTo(lobby.path("drawCommitment").asString());
            assertThat(drawn.path("lobbySize").asLong()).isEqualTo(1);
        } finally {
            client.close(eventId);
        }
    }

    @Test
    void aBuyerWithNothingToWaitForGetsOneAnswer() {
        String nobody = "nobody-" + UUID.randomUUID();
        try (SseClient noRoom = open(eventId, nobody)) {
            assertThat(next(noRoom).path("status").asString()).isEqualTo("CLOSED");
            assertThat(noRoom.endedWithin(SOON)).isTrue();
        }
        client.open(eventId, 1, "60s", "60s");
        try (SseClient notJoined = open(eventId, nobody)) {
            assertThat(next(notJoined).path("status").asString()).isEqualTo("NOT_IN_QUEUE");
            assertThat(notJoined.endedWithin(SOON)).isTrue();
        } finally {
            client.close(eventId);
        }
        assertThat(Http.verbatim(port).get("/events/" + eventId + "/queue/me/stream").statusCode()).isEqualTo(401);
    }

    private List<String> join(int count) {
        List<String> buyers = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String buyer = "stream-" + i + "-" + UUID.randomUUID();
            assertThat(client.join(eventId, buyer).statusCode()).isEqualTo(200);
            buyers.add(buyer);
        }
        return buyers;
    }

    private SseClient open(String event, String buyer) {
        return SseClient.open(port, "/events/" + event + "/queue/me/stream", buyer);
    }

    private static JsonNode next(SseClient stream) {
        SseClient.Event[] event = new SseClient.Event[1];
        await().atMost(SOON).until(() -> (event[0] = stream.next(Duration.ofMillis(200))) != null);
        assertThat(event[0].name()).isEqualTo("queue");
        return JSON.readTree(event[0].data());
    }
}
