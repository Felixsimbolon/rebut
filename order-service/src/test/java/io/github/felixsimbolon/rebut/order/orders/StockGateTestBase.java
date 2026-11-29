package io.github.felixsimbolon.rebut.order.orders;

import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.GenericContainer;

/**
 * Pattern B switched on. The reconciliation interval is long so it only acts when a test asks, and the shared Redis
 * is emptied before each test.
 */
@TestPropertySource(properties = {
        "order.stock-gate.enabled=true",
        "order.stock-gate.reconcile-interval=1h",
        "order.stock-gate.redis-timeout=300ms",
        "order.stock-gate.consecutive-failures-to-skip=100"
})
abstract class StockGateTestBase extends KafkaTestBase {

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    @Qualifier("redis")
    GenericContainer<?> redisContainer;

    private boolean paused;

    @BeforeEach
    void emptyRedis() {
        // The first command opens the connection, which can take longer than the command timeout.
        await().atMost(Duration.ofSeconds(10)).ignoreExceptions().until(() -> {
            try (var connection = redis.getRequiredConnectionFactory().getConnection()) {
                connection.serverCommands().flushAll();
            }
            return true;
        });
    }

    @AfterEach
    void startRedisAgain() {
        if (paused) {
            redisContainer.getDockerClient().unpauseContainerCmd(redisContainer.getContainerId()).exec();
            paused = false;
        }
    }

    void pauseRedis() {
        redisContainer.getDockerClient().pauseContainerCmd(redisContainer.getContainerId()).exec();
        paused = true;
    }

    String counterKey(UUID category) {
        return "stock:category:" + category;
    }

    void setCounter(UUID category, long value) {
        redis.opsForValue().set(counterKey(category), Long.toString(value));
    }

    Long counter(UUID category) {
        String value = redis.opsForValue().get(counterKey(category));
        return value == null ? null : Long.parseLong(value);
    }

    boolean tookStock(UUID orderId) {
        return Boolean.TRUE.equals(jdbc.sql("SELECT took_stock FROM orders WHERE id = :id")
                .param("id", orderId).query(Boolean.class).single());
    }
}
