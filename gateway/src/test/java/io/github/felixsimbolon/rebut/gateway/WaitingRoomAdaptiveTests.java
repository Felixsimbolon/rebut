package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
import tools.jackson.databind.JsonNode;

/**
 * Two gateway instances, both forwarding orders and both running an admitter, with one second health windows. The room
 * has its own orders pumped through both, so the signal is the sum of the two.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.waiting-room.tick=200ms",
        "gateway.waiting-room.health-window=1s",
        "gateway.waiting-room.min-samples=3",
        "gateway.rate-limit.write.capacity=100000",
        "gateway.rate-limit.write.refill-tokens=100000",
        "gateway.rate-limit.write.refill-period=1s"
})
class WaitingRoomAdaptiveTests {

    private static final StubUpstream INVENTORY = new StubUpstream("inventory", false);
    private static final StubUpstream ORDER = new StubUpstream("order", false);
    private static ConfigurableApplicationContext second;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestInfra.register(registry);
        registry.add("gateway.inventory-url", INVENTORY::url);
        registry.add("gateway.order-url", ORDER::url);
    }

    @BeforeAll
    static void startSecondInstance() {
        second = new SpringApplicationBuilder(GatewayApplication.class)
                .run("--server.port=0",
                        "--gateway.order-url=" + ORDER.url(),
                        "--gateway.inventory-url=" + INVENTORY.url(),
                        "--spring.data.redis.host=" + TestInfra.REDIS.getHost(),
                        "--spring.data.redis.port=" + TestInfra.REDIS.getMappedPort(6379),
                        "--gateway.waiting-room.tick=200ms",
                        "--gateway.waiting-room.health-window=1s",
                        "--gateway.waiting-room.min-samples=3",
                        "--gateway.rate-limit.write.capacity=100000",
                        "--gateway.rate-limit.write.refill-tokens=100000",
                        "--gateway.rate-limit.write.refill-period=1s");
    }

    @AfterAll
    static void stop() {
        second.close();
        INVENTORY.close();
        ORDER.close();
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
    void goodOrdersRaiseTheStoredRateOneStepPerIntervalHoweverManyGateways() throws Exception {
        RoomClient client = new RoomClient(port, managementPort, INVENTORY, redis);
        String eventId = client.newEvent(100)[0];
        Http management = new Http(managementPort);
        ORDER.respondTo("/orders", 202, "{\"orderId\":\"stub-order\"}");
        long started = System.nanoTime();
        open(management, eventId, "{\"mode\":\"ADAPTIVE\",\"rate\":10,\"minRate\":1,\"maxRate\":500,"
                + "\"targetP95\":\"30s\",\"maxErrorShare\":1}");

        ScheduledExecutorService orders = pumpOrders();
        try {
            await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(200))
                    .until(() -> changes(eventId, "up") >= 3);
        } finally {
            orders.shutdownNow();
            orders.awaitTermination(10, TimeUnit.SECONDS);
        }
        // The last window with orders in it has been judged once it is two windows old.
        Thread.sleep(Duration.ofSeconds(4));
        long intervals = Duration.ofNanos(System.nanoTime() - started).toSeconds();

        int ups = changes(eventId, "up");
        assertThat(ups).isLessThanOrEqualTo((int) intervals + 1);
        assertThat(redis.opsForHash().get("wr:config:" + eventId, "rate")).isEqualTo(Integer.toString(10 + 2 * ups));
        JsonNode status = RoomClient.json(management.get("/actuator/waitingroom/" + eventId));
        assertThat(status.path("mode").asString()).isEqualTo("ADAPTIVE");
        assertThat(status.path("lastDirection").asString()).isEqualTo("UP");
        assertThat(status.path("lastErrorShare").asDouble()).isZero();
        assertThat(status.has("lastP95Ms")).isTrue();
        assertThat(status.has("lastAdjustedAt")).isTrue();
        assertThat(management.get("/actuator/prometheus").body())
                .contains("gateway_waitingroom_rate{", "event=\"" + eventId + "\"");
        client.close(eventId);
    }

    @Test
    void failingOrdersHalveTheRateDownToTheMinimum() throws Exception {
        RoomClient client = new RoomClient(port, managementPort, INVENTORY, redis);
        String eventId = client.newEvent(100)[0];
        Http management = new Http(managementPort);
        ORDER.respondTo("/orders", 500, "{\"status\":500}");
        open(management, eventId,
                "{\"mode\":\"ADAPTIVE\",\"rate\":16,\"minRate\":3,\"maxRate\":50,\"maxErrorShare\":0}");

        ScheduledExecutorService orders = pumpOrders();
        try {
            await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(200))
                    .until(() -> "3".equals(redis.opsForHash().get("wr:config:" + eventId, "rate")));
        } finally {
            orders.shutdownNow();
            orders.awaitTermination(10, TimeUnit.SECONDS);
        }

        // 16, 8, 4, then the floor of 3.
        assertThat(changes(eventId, "down")).isEqualTo(3);
        assertThat(RoomClient.json(management.get("/actuator/waitingroom/" + eventId)).path("lastDirection")
                .asString()).isEqualTo("DOWN");
        client.close(eventId);
    }

    private static void open(Http management, String eventId, String settings) {
        HttpResponse<String> response = management.post("/actuator/waitingroom/" + eventId, settings,
                "Content-Type", "application/json");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }

    /** Orders for a category without a room, alternating between the instances; each from its own buyer. */
    private ScheduledExecutorService pumpOrders() {
        List<Http> gateways = List.of(new Http(port),
                new Http(Integer.parseInt(second.getEnvironment().getProperty("local.server.port"))));
        String body = "{\"categoryId\":\"" + UUID.randomUUID() + "\",\"quantity\":1}";
        AtomicInteger sent = new AtomicInteger();
        ScheduledExecutorService pool = Executors.newSingleThreadScheduledExecutor();
        pool.scheduleAtFixedRate(() -> gateways.get(sent.incrementAndGet() % gateways.size())
                .post("/orders", body, "X-Buyer-Id", "pump-" + UUID.randomUUID(), "Content-Type", "application/json"),
                0, 50, TimeUnit.MILLISECONDS);
        return pool;
    }

    private int changes(String eventId, String direction) {
        int total = 0;
        for (MeterRegistry registry : List.of(meters, second.getBean(MeterRegistry.class))) {
            Counter counter = registry.find("gateway.waitingroom.rate_changes").tag("event", eventId)
                    .tag("direction", direction).counter();
            total += counter == null ? 0 : (int) counter.count();
        }
        return total;
    }
}
