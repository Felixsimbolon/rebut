package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.dockerjava.api.DockerClient;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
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

/**
 * The room has its own command timeout, longer than the rate limit's 500 ms. A pause shorter than it is only a slow
 * answer; a pause longer than it is a 503 with Retry-After. Pausing keeps the connection open, like a stalled host.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.waiting-room.tick=1s",
        "gateway.waiting-room.redis-timeout=2s",
        "gateway.waiting-room.retry-after=3s",
        "gateway.rate-limit.read.capacity=100000",
        "gateway.rate-limit.read.refill-tokens=100000",
        "gateway.rate-limit.read.refill-period=1s"
})
class WaitingRoomSlowRedisTests {

    private static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:8.10.3")).withExposedPorts(6379);
    private static final DockerClient DOCKER = DockerClientFactory.instance().client();

    static {
        REDIS.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("gateway.order-url", TestInfra.ORDER::url);
        registry.add("gateway.inventory-url", TestInfra.INVENTORY::url);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @AfterAll
    static void stopRedis() {
        REDIS.stop();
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

    @BeforeEach
    void setUp() {
        client = new RoomClient(port, managementPort, TestInfra.INVENTORY, redis);
        String[] ids = client.newEvent(10);
        eventId = ids[0];
        client.open(eventId, 1, "60s", "60s");
    }

    @AfterEach
    void leaveRedisRunning() {
        try {
            DOCKER.unpauseContainerCmd(REDIS.getContainerId()).exec();
        } catch (RuntimeException e) {
            // Already running.
        }
        client.close(eventId);
    }

    @Test
    void aReplyThatTakesLongerThanTheRateLimitsTimeoutButShorterThanTheRoomsIsAnsweredNormally() throws Exception {
        String buyer = "slow-" + UUID.randomUUID();
        assertThat(RoomClient.status(client.join(eventId, buyer))).isIn("WAITING", "ADMITTED");
        double failuresBefore = meters.counter("gateway.waitingroom.redis_failures").count();

        DOCKER.pauseContainerCmd(REDIS.getContainerId()).exec();
        long started = System.nanoTime();
        CompletableFuture<HttpResponse<String>> poll = CompletableFuture.supplyAsync(() -> client.me(eventId, buyer));
        Thread.sleep(900);
        DOCKER.unpauseContainerCmd(REDIS.getContainerId()).exec();

        HttpResponse<String> response = poll.get();
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(RoomClient.status(response)).isIn("WAITING", "ADMITTED");
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThan(Duration.ofMillis(500));
        assertThat(meters.counter("gateway.waitingroom.redis_failures").count()).isEqualTo(failuresBefore);
    }

    @Test
    void aRedisThatStaysSilentPastTheRoomsTimeoutAnswers503WithRetryAfterAndCountsATimeout() {
        String buyer = "silent-" + UUID.randomUUID();
        double failuresBefore = meters.counter("gateway.waitingroom.redis_failures").count();
        double timeoutsBefore = meters.counter("gateway.waitingroom.redis_timeouts").count();

        DOCKER.pauseContainerCmd(REDIS.getContainerId()).exec();
        long started = System.nanoTime();
        HttpResponse<String> response = client.join(eventId, buyer);
        Duration waited = Duration.ofNanos(System.nanoTime() - started);
        DOCKER.unpauseContainerCmd(REDIS.getContainerId()).exec();

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.headers().firstValue("Retry-After")).contains("3");
        assertThat(response.headers().firstValue("Content-Type").orElse("")).contains("application/problem+json");
        assertThat(waited).isGreaterThanOrEqualTo(Duration.ofMillis(1500)).isLessThan(Duration.ofSeconds(10));
        assertThat(meters.counter("gateway.waitingroom.redis_failures").count()).isGreaterThan(failuresBefore);
        assertThat(meters.counter("gateway.waitingroom.redis_timeouts").count()).isGreaterThan(timeoutsBefore);

        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(300))
                .until(() -> client.join(eventId, buyer).statusCode() == 200);
    }
}
