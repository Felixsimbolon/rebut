package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class WaitingRoomAdaptiveTest extends E2eTest {

    /** Enough orders that every health window passes the minimum sample count with room to spare. */
    private static final Duration BETWEEN_ORDERS = Duration.ofMillis(200);

    @Test
    void theRateHalvesWhileOrderMissesTheTargetAndClimbsWhenItMeetsIt() {
        // The gateway judges all of POST /orders, so the orders that move the rate can go to an event without a room.
        UUID ordered = Api.createCategory(10_000).categoryId();
        UUID eventId = Api.createCategory(10).eventId();
        double window = Stack.configSeconds("gateway", "health-window");
        Duration bound = Duration.ofSeconds(Math.round(window * 12));
        try (ScheduledExecutorService orders = Executors.newSingleThreadScheduledExecutor()) {
            orders.scheduleAtFixedRate(() -> Thread.startVirtualThread(() -> order(ordered)), 0, BETWEEN_ORDERS.toMillis(), TimeUnit.MILLISECONDS);
            try {
                // No order can be answered within a millisecond.
                Api.openRoom(eventId, Map.of("mode", "ADAPTIVE", "rate", 16, "minRate", 2, "maxRate", 40, "targetP95", "1ms"));
                await().atMost(bound).pollInterval(Duration.ofSeconds(1))
                        .until(() -> room(eventId).path("rate").asInt() == 2);
                JsonNode slow = room(eventId);
                assertThat(slow.path("lastDirection").asString()).isEqualTo("DOWN");
                assertThat(slow.path("lastP95Ms").asLong()).as("p95 that was judged").isGreaterThan(1);

                Api.openRoom(eventId, Map.of("mode", "ADAPTIVE", "rate", 2, "minRate", 2, "maxRate", 40, "targetP95", "30s"));
                await().atMost(bound).pollInterval(Duration.ofSeconds(1))
                        .until(() -> room(eventId).path("rate").asInt() >= 6);
                JsonNode fast = room(eventId);
                assertThat(fast.path("lastDirection").asString()).isEqualTo("UP");
                summary("room adaptive", "climbedTo=" + fast.path("rate").asInt() + " lastP95Ms="
                        + fast.path("lastP95Ms").asLong());
            } finally {
                orders.shutdownNow();
            }
        } finally {
            Api.closeRoom(eventId);
        }
    }

    private static void order(UUID categoryId) {
        String buyerId = "load-" + UUID.randomUUID();
        try {
            Api.placeOnce(buyerId, "key-" + buyerId, categoryId, 1);
        } catch (IOException e) {
            // One order less in the window is no harm.
        }
    }

    private static JsonNode room(UUID eventId) {
        Api.Answer answer = Api.roomStatus(eventId);
        assertThat(answer.status()).as("room status: %s", answer.body()).isEqualTo(200);
        return Api.JSON.readTree(answer.body());
    }
}
