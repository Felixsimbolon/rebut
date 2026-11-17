package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Two gateway instances share one Redis and both run an admitter; together they must not beat the room's rate. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.waiting-room.tick=500ms",
        "gateway.rate-limit.read.capacity=100000",
        "gateway.rate-limit.read.refill-tokens=100000",
        "gateway.rate-limit.read.refill-period=1s"
})
class WaitingRoomRateTests {

    private static final StubUpstream INVENTORY = new StubUpstream("inventory", false);
    private static ConfigurableApplicationContext second;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestInfra.register(registry);
        registry.add("gateway.inventory-url", INVENTORY::url);
    }

    @BeforeAll
    static void startSecondInstance() {
        second = new SpringApplicationBuilder(GatewayApplication.class)
                // Command line arguments, because default properties would lose to the values in application.yml.
                .run("--server.port=0",
                        "--gateway.order-url=" + TestInfra.ORDER.url(),
                        "--gateway.inventory-url=" + INVENTORY.url(),
                        "--spring.data.redis.host=" + TestInfra.REDIS.getHost(),
                        "--spring.data.redis.port=" + TestInfra.REDIS.getMappedPort(6379),
                        "--gateway.waiting-room.tick=500ms",
                        "--gateway.rate-limit.read.capacity=100000",
                        "--gateway.rate-limit.read.refill-tokens=100000",
                        "--gateway.rate-limit.read.refill-period=1s");
    }

    @AfterAll
    static void stopSecondInstance() {
        second.close();
        INVENTORY.close();
    }

    @Value("${local.server.port}")
    int port;

    @Value("${local.management.port}")
    int managementPort;

    @Autowired
    StringRedisTemplate redis;

    @Test
    void noTickAdmitsMoreThanTheRateEvenWithTwoInstancesAdmitting() {
        RoomClient client = new RoomClient(port, managementPort, INVENTORY, redis);
        String eventId = client.newEvent(100)[0];
        client.open(eventId, 4, "60s", "120s");
        int buyers = 12;
        for (int i = 0; i < buyers; i++) {
            client.join(eventId, "rate-" + i + "-" + UUID.randomUUID());
        }

        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(200))
                .until(() -> redis.keys("wr:token:" + eventId + ":*").size() == buyers);

        Map<Long, Integer> perTick = new TreeMap<>();
        Set<String> tokenKeys = redis.keys("wr:token:" + eventId + ":*");
        for (String key : tokenKeys) {
            long tick = Long.parseLong((String) redis.opsForHash().get(key, "tick"));
            perTick.merge(tick, 1, Integer::sum);
        }

        // Rate 4 per second with a 500 ms tick is 2 per tick, so 12 buyers need at least 6 separate ticks.
        assertThat(perTick.values()).allMatch(count -> count <= 2);
        assertThat(perTick).hasSizeGreaterThanOrEqualTo(6);
        assertThat(perTick.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(buyers);
        assertThat(second.getBean(MeterRegistry.class).find("gateway.waitingroom.queue_length")
                .tag("event", eventId).gauge()).as("the second instance ran its admitter for the room").isNotNull();

        client.close(eventId);
    }
}
