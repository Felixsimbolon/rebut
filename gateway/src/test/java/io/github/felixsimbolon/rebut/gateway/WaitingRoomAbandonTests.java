package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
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

/** A 500 ms tick and a rate of 2 per second admit one buyer per tick. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.waiting-room.tick=500ms",
        "gateway.rate-limit.read.capacity=100000",
        "gateway.rate-limit.read.refill-tokens=100000",
        "gateway.rate-limit.read.refill-period=1s"
})
class WaitingRoomAbandonTests {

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
    void aBuyerWhoStopsPollingIsSkippedAndRemovedAndMayRejoinAtTheBack() {
        String eventId = client.newEvent(10)[0];
        client.open(eventId, 2, "60s", "2s");
        double skippedBefore = meters.counter("gateway.waitingroom.skipped_abandoned").count();

        List<String> fillers = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            fillers.add("filler-" + i + "-" + UUID.randomUUID());
        }
        String leaver = "leaver-" + UUID.randomUUID();
        String keeper = "keeper-" + UUID.randomUUID();
        List<String> pollers = new ArrayList<>(fillers);
        pollers.add(keeper);

        fillers.forEach(buyer -> client.join(eventId, buyer));
        assertThat(RoomClient.json(client.join(eventId, leaver)).path("position").asInt()).isBetween(1, 7);
        client.join(eventId, keeper);

        // The leaver never polls again. Everyone else polls well inside the abandon timeout.
        ScheduledExecutorService polling = Executors.newSingleThreadScheduledExecutor();
        try {
            polling.scheduleWithFixedDelay(() -> pollers.forEach(buyer -> client.me(eventId, buyer)), 0, 300,
                    TimeUnit.MILLISECONDS);

            await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(300)).untilAsserted(() -> {
                assertThat(meters.counter("gateway.waitingroom.skipped_abandoned").count() - skippedBefore)
                        .isEqualTo(1);
                assertThat(RoomClient.status(client.me(eventId, keeper))).isEqualTo("ADMITTED");
            });
        } finally {
            polling.shutdownNow();
        }

        assertThat(RoomClient.status(client.me(eventId, leaver))).isEqualTo("NOT_IN_QUEUE");
        assertThat(redis.opsForHash().get("wr:token:" + eventId + ":" + leaver, "token")).isNull();
        assertThat(redis.opsForZSet().score("wr:queue:" + eventId, leaver)).isNull();
        assertThat(redis.opsForZSet().score("wr:seen:" + eventId, leaver)).isNull();

        // Back in the queue with the earlier buyers gone, so the leaver is next in line.
        assertThat(RoomClient.status(client.join(eventId, leaver))).isIn("WAITING", "ADMITTED");

        client.close(eventId);
    }
}
