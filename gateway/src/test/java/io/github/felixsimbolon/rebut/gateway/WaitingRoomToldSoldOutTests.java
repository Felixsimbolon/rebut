package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** A buyer told SOLD_OUT has stopped polling, so tickets coming back must not turn into a token for them. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.waiting-room.tick=1s",
        "gateway.waiting-room.sold-out-check-interval=1s",
        "gateway.rate-limit.read.capacity=100000",
        "gateway.rate-limit.read.refill-tokens=100000",
        "gateway.rate-limit.read.refill-period=1s"
})
class WaitingRoomToldSoldOutTests {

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

    @Test
    void aBuyerToldSoldOutGetsNoTokenWhenTicketsReturnWhileAnUntoldBuyerDoesAndTheOthersKeepTheirOrder() {
        RoomClient client = new RoomClient(port, managementPort, INVENTORY, redis);
        String[] ids = client.newEvent(4);
        String eventId = ids[0];
        String categoryId = ids[1];
        client.open(eventId, 1, "60s", "60s");
        String queueKey = "wr:queue:" + eventId;

        // Rate 1 admits one buyer a tick, so the buyers at the back are still queued when the tickets run out.
        client.awaitFreshTick(eventId);
        List<String> buyers = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            buyers.add("b" + i + "-" + UUID.randomUUID());
        }
        buyers.forEach(buyer -> client.join(eventId, buyer));
        String told = buyers.get(6);
        String untold = buyers.get(7);
        double removedBefore = meters.counter("gateway.waitingroom.sold_out_removed").count();
        double seenBefore = meters.counter("gateway.waitingroom.admitted_seen").count();
        double issuedBefore = meters.counter("gateway.waitingroom.admitted").count();

        try {
            INVENTORY.respondTo("/events/" + eventId + "/categories", 200, RoomClient.categoryList(categoryId, 0));
            await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(200)).untilAsserted(() ->
                    assertThat(RoomClient.status(client.me(eventId, told))).isEqualTo("SOLD_OUT"));

            // The told buyer is gone from the queue; everyone else keeps the join order and an exact rank.
            List<String> queued = new ArrayList<>(redis.opsForZSet().range(queueKey, 0, -1));
            List<String> expected = buyers.stream().filter(b -> !b.equals(told)
                    && Boolean.FALSE.equals(redis.hasKey("wr:token:" + eventId + ":" + b))).toList();
            assertThat(queued).containsExactlyElementsOf(expected).doesNotContain(told).endsWith(untold);
            assertThat(redis.opsForZSet().rank(queueKey, untold)).isEqualTo((long) queued.size() - 1);
            assertThat(redis.opsForZSet().score("wr:seen:" + eventId, told)).isNull();
            assertThat(meters.counter("gateway.waitingroom.sold_out_removed").count()).isEqualTo(removedBefore + 1);

            // Telling the same buyer again changes nothing and is not counted twice.
            assertThat(RoomClient.status(client.me(eventId, told))).isEqualTo("SOLD_OUT");
            assertThat(meters.counter("gateway.waitingroom.sold_out_removed").count()).isEqualTo(removedBefore + 1);

            INVENTORY.respondTo("/events/" + eventId + "/categories", 200, RoomClient.categoryList(categoryId, 4));
            await().atMost(Duration.ofSeconds(40)).pollInterval(Duration.ofMillis(300)).untilAsserted(() ->
                    assertThat(redis.hasKey("wr:token:" + eventId + ":" + untold)).isTrue());

            assertThat(redis.hasKey("wr:token:" + eventId + ":" + told)).isFalse();
            // The untold buyer was last, so everyone ahead was admitted first, in join order.
            List<Long> ticks = new ArrayList<>();
            for (String buyer : buyers) {
                Object tick = redis.opsForHash().get("wr:token:" + eventId + ":" + buyer, "tick");
                if (tick != null) {
                    ticks.add(Long.parseLong(tick.toString()));
                }
            }
            assertThat(ticks).hasSize(buyers.size() - 1).isSorted();

            // One more tick with nothing queued: still no token for the told buyer, who may join again at the back.
            await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(500)).untilAsserted(() ->
                    assertThat(RoomClient.status(client.me(eventId, told))).isEqualTo("NOT_IN_QUEUE"));
            assertThat(redis.hasKey("wr:token:" + eventId + ":" + told)).isFalse();
            assertThat(RoomClient.status(client.me(eventId, untold))).isEqualTo("ADMITTED");
            assertThat(meters.counter("gateway.waitingroom.admitted_seen").count()).isEqualTo(seenBefore + 1);
            assertThat(meters.counter("gateway.waitingroom.admitted").count())
                    .isGreaterThanOrEqualTo(issuedBefore + buyers.size() - 1);
            assertThat(RoomClient.status(client.join(eventId, told))).isEqualTo("WAITING");
        } finally {
            client.close(eventId);
        }
    }
}
