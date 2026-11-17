package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.http.HttpResponse;
import java.time.Duration;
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
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/** Own Redis on a fixed host port, so it can be stopped and started again at the same address. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.waiting-room.tick=300ms",
        "gateway.waiting-room.retry-after=3s",
        "gateway.rate-limit.read.capacity=100000",
        "gateway.rate-limit.read.refill-tokens=100000",
        "gateway.rate-limit.read.refill-period=1s",
        "gateway.rate-limit.write.capacity=100000",
        "gateway.rate-limit.write.refill-tokens=100000",
        "gateway.rate-limit.write.refill-period=1s"
})
class WaitingRoomRedisDownTests {

    private static final int REDIS_PORT = freePort();
    private static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:8.10.3"))
            .withExposedPorts(6379)
            .withCreateContainerCmdModifier(cmd -> cmd.withHostConfig(new HostConfig()
                    .withPortBindings(new PortBinding(Ports.Binding.bindPort(REDIS_PORT), new ExposedPort(6379)))));
    private static final DockerClient DOCKER = DockerClientFactory.instance().client();
    private static final StubUpstream INVENTORY = new StubUpstream("inventory", false);
    private static final StubUpstream ORDER = new StubUpstream("order", false);

    static {
        REDIS.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("gateway.order-url", ORDER::url);
        registry.add("gateway.inventory-url", INVENTORY::url);
        registry.add("spring.data.redis.host", () -> "127.0.0.1");
        registry.add("spring.data.redis.port", () -> REDIS_PORT);
    }

    @AfterAll
    static void stop() {
        REDIS.stop();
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

    RoomClient client;
    String eventId;
    String categoryId;

    @BeforeEach
    void setUp() {
        client = new RoomClient(port, managementPort, INVENTORY, redis);
        String[] ids = client.newEvent(10);
        eventId = ids[0];
        categoryId = ids[1];
        ORDER.reset();
    }

    @Test
    void withRedisStoppedTheRoomAnswers503ButOrdersForOtherCategoriesStillPass() {
        client.open(eventId, 10, "60s", "60s");
        String buyer = "down-" + UUID.randomUUID();
        client.join(eventId, buyer);
        await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(100))
                .until(() -> "ADMITTED".equals(RoomClient.status(client.me(eventId, buyer))));
        String token = RoomClient.json(client.me(eventId, buyer)).path("admissionToken").asString("");
        assertThat(client.placeOrder(categoryId, buyer, token).statusCode()).isEqualTo(202);
        double failuresBefore = meters.counter("gateway.waitingroom.redis_failures").count();
        ORDER.reset();

        DOCKER.stopContainerCmd(REDIS.getContainerId()).exec();
        try {
            assertUnavailable(client.join(eventId, buyer));
            assertUnavailable(client.me(eventId, buyer));
            // Even a token that was good a moment ago cannot be checked, so the order is not let through.
            assertUnavailable(client.placeOrder(categoryId, buyer, token));
            assertUnavailable(client.placeOrder(categoryId, buyer, null));
            assertThat(ORDER.received()).isEmpty();
            assertThat(meters.counter("gateway.waitingroom.redis_failures").count()).isGreaterThan(failuresBefore);

            String unroomed = UUID.randomUUID().toString();
            assertThat(client.placeOrder(unroomed, "free-" + UUID.randomUUID(), null).statusCode()).isEqualTo(202);
            assertThat(new Http(port).post("/orders", "{}", "X-Buyer-Id", "free", "Content-Type",
                    "application/json").statusCode()).isEqualTo(202);
            assertThat(ORDER.received()).hasSize(2);
        } finally {
            DOCKER.startContainerCmd(REDIS.getContainerId()).exec();
        }

        // Redis may come back without its data, so the admin opens the room again before anyone queues.
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
            client.open(eventId, 10, "60s", "60s");
            assertThat(client.join(eventId, buyer).statusCode()).isEqualTo(200);
        });
        client.close(eventId);
    }

    @Test
    void withRedisPausedTheCommandsTimeOutAndTheRoomAnswers503() {
        client.open(eventId, 10, "60s", "60s");
        DOCKER.pauseContainerCmd(REDIS.getContainerId()).exec();
        try {
            long started = System.nanoTime();
            assertUnavailable(client.join(eventId, "paused-" + UUID.randomUUID()));
            assertUnavailable(client.placeOrder(categoryId, "paused-buyer", "any-token"));
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
            assertThat(ORDER.received()).isEmpty();
        } finally {
            DOCKER.unpauseContainerCmd(REDIS.getContainerId()).exec();
        }

        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(300))
                .until(() -> client.join(eventId, "after-pause").statusCode() == 200);
        client.close(eventId);
    }

    private static void assertUnavailable(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.headers().firstValue("Retry-After")).contains("3");
        assertThat(response.headers().firstValue("Content-Type").orElse("")).contains("application/problem+json");
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
