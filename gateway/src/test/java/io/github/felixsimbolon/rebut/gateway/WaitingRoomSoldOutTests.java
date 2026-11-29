package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** A 1 second tick and a rate of 1 admit one buyer per tick; Inventory is checked at most once a second. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.waiting-room.tick=1s",
        "gateway.waiting-room.sold-out-check-interval=1s",
        "gateway.rate-limit.read.capacity=100000",
        "gateway.rate-limit.read.refill-tokens=100000",
        "gateway.rate-limit.read.refill-period=1s"
})
class WaitingRoomSoldOutTests {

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

    @Test
    void whenEveryCategoryShowsZeroWaitingBuyersAreToldSoldOutAndAdmissionStopsUntilTicketsReturnForNewcomers() {
        RoomClient client = new RoomClient(port, managementPort, INVENTORY, redis);
        String[] ids = client.newEvent(0);
        String eventId = ids[0];
        String categoryId = ids[1];
        client.open(eventId, 1, "60s", "60s");

        List<String> buyers = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            buyers.add("late-" + i + "-" + UUID.randomUUID());
        }
        buyers.forEach(buyer -> client.join(eventId, buyer));
        long openedAt = System.nanoTime();

        // Polling keeps the buyers from being dropped as abandoned while the test waits.
        ScheduledExecutorService polling = Executors.newSingleThreadScheduledExecutor();
        polling.scheduleWithFixedDelay(() -> buyers.forEach(buyer -> client.me(eventId, buyer)), 0, 300,
                TimeUnit.MILLISECONDS);
        try {
            await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(300)).untilAsserted(() ->
                    assertThat(buyers.stream().filter(b -> "SOLD_OUT".equals(RoomClient.status(client.me(eventId, b))))
                            .count()).isGreaterThanOrEqualTo(3));

            long admittedSoFar = redis.keys("wr:token:" + eventId + ":*").size();
            assertThat(admittedSoFar).isLessThan(buyers.size());
            TimeUnit.MILLISECONDS.sleep(2500);
            assertThat((long) redis.keys("wr:token:" + eventId + ":*").size()).isEqualTo(admittedSoFar);

            // A buyer who was never in the queue is told the same instead of joining it.
            assertThat(RoomClient.status(client.join(eventId, "newcomer-" + UUID.randomUUID()))).isEqualTo("SOLD_OUT");
            assertThat(management(eventId)).contains("\"soldOut\":true");

            long checks = INVENTORY.received().stream()
                    .filter(request -> request.path().equals("/events/" + eventId + "/categories")).count();
            double seconds = (System.nanoTime() - openedAt) / 1e9;
            assertThat(checks).as("reads of Inventory's list over %.1f seconds", seconds)
                    .isLessThanOrEqualTo((long) Math.ceil(seconds) + 2);

            // Tickets come back, for instance holds that ran out. Those told SOLD_OUT left the queue, so a buyer
            // who joins now is the one who gets the next token.
            INVENTORY.respondTo("/events/" + eventId + "/categories", 200, RoomClient.categoryList(categoryId, 4));
            String returning = "returning-" + UUID.randomUUID();
            await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(500)).untilAsserted(() ->
                    assertThat(RoomClient.status(client.join(eventId, returning))).isIn("WAITING", "ADMITTED"));
            await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(500)).untilAsserted(() ->
                    assertThat(RoomClient.status(client.me(eventId, returning))).isEqualTo("ADMITTED"));
            assertThat(management(eventId)).contains("\"soldOut\":false");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            polling.shutdownNow();
            client.close(eventId);
        }
    }

    private String management(String eventId) {
        return new Http(managementPort).get("/actuator/waitingroom/" + eventId).body();
    }
}
