package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.dockerjava.api.DockerClient;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/** Pausing Redis makes its commands time out without closing the connection, as a GC pause or a swapping host would. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.rate-limit.write.capacity=3",
        "gateway.rate-limit.write.refill-tokens=1",
        "gateway.rate-limit.write.refill-period=1h",
        "gateway.rate-limit.redis-timeout=300ms",
        "gateway.rate-limit.consecutive-failures-to-skip=3",
        "gateway.rate-limit.redis-retry-interval=3s"
})
class SlowRedisTests {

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

    @Autowired
    MeterRegistry meters;

    Http http;

    @BeforeEach
    void setUp() {
        http = new Http(port);
        TestInfra.ORDER.reset();
    }

    @AfterEach
    void leaveRedisRunning() {
        try {
            DOCKER.unpauseContainerCmd(REDIS.getContainerId()).exec();
        } catch (RuntimeException e) {
            // Already running.
        }
    }

    @Test
    void theConnectionIsOpenedAtStartupBeforeAnyRequest() throws IOException, InterruptedException {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(REDIS.execInContainer("redis-cli", "exists", "write:warm-up").getStdout().trim())
                        .isEqualTo("1"));
    }

    @Test
    void oneSlowCallLetsThatRequestThroughAndLeavesLimitingOn() {
        String slow = "slow-" + UUID.randomUUID();
        assertThat(placeOrder("fine-" + UUID.randomUUID()).statusCode()).isEqualTo(202);
        double failedOpenBefore = failOpenCount();

        pause();
        assertThat(placeOrder(slow).statusCode()).isEqualTo(202);
        unpause();

        assertThat(failOpenCount()).isEqualTo(failedOpenBefore + 1);
        assertLimitingIsOn();
        assertThat(failOpenCount()).isEqualTo(failedOpenBefore + 1);
    }

    @Test
    void slowCallsInFlightTogetherCountAsOneIncident() {
        double failedOpenBefore = failOpenCount();

        pause();
        List<CompletableFuture<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String buyer = "burst-" + UUID.randomUUID();
            calls.add(CompletableFuture.supplyAsync(() -> placeOrder(buyer).statusCode()));
        }
        calls.forEach(call -> assertThat(call.join()).isEqualTo(202));
        unpause();

        assertThat(failOpenCount()).isEqualTo(failedOpenBefore + 10);
        assertLimitingIsOn();
        assertThat(failOpenCount()).isEqualTo(failedOpenBefore + 10);
    }

    @Test
    void threeSlowCallsInARowSwitchLimitingOffUntilTheRetryIntervalPasses() {
        double failedOpenBefore = failOpenCount();

        pause();
        for (int i = 0; i < 3; i++) {
            assertThat(placeOrder("slow-" + UUID.randomUUID()).statusCode()).isEqualTo(202);
        }
        unpause();

        String buyer = "skipped-" + UUID.randomUUID();
        for (int i = 0; i < 5; i++) {
            assertThat(placeOrder(buyer).statusCode()).isEqualTo(202);
        }
        assertThat(failOpenCount()).isEqualTo(failedOpenBefore + 8);

        await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
            double before = failOpenCount();
            placeOrder("probe-" + UUID.randomUUID());
            assertThat(failOpenCount()).isEqualTo(before);
        });
        assertLimitingIsOn();
    }

    private void assertLimitingIsOn() {
        String buyer = "limited-" + UUID.randomUUID();
        for (int i = 0; i < 3; i++) {
            assertThat(placeOrder(buyer).statusCode()).isEqualTo(202);
        }
        assertThat(placeOrder(buyer).statusCode()).isEqualTo(429);
    }

    private void pause() {
        DOCKER.pauseContainerCmd(REDIS.getContainerId()).exec();
    }

    private void unpause() {
        DOCKER.unpauseContainerCmd(REDIS.getContainerId()).exec();
    }

    private HttpResponse<String> placeOrder(String buyer) {
        return http.post("/orders", "{}", "X-Buyer-Id", buyer, "Idempotency-Key", UUID.randomUUID().toString(),
                "Content-Type", "application/json");
    }

    private double failOpenCount() {
        return meters.counter("gateway.ratelimit.failopen").count();
    }
}
