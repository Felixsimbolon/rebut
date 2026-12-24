package io.github.felixsimbolon.rebut.inventory.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.inventory.InventoryTest;
import io.github.felixsimbolon.rebut.inventory.hold.HoldStatus;
import io.github.felixsimbolon.rebut.inventory.hold.Holds;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.containers.GenericContainer;

/** The test TTL is two seconds, see InventoryTest. */
@InventoryTest
class CategoryCacheTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    CatalogRepository catalog;

    @Autowired
    Holds holds;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    MeterRegistry registry;

    @Autowired
    @Qualifier("redis")
    GenericContainer<?> redisContainer;

    private boolean paused;

    @BeforeEach
    void emptyDatabaseAndCache() {
        jdbc.sql("TRUNCATE seat, hold, ticket_category, event, outbox, inbox").update();
        // The first command opens the connection, which can take longer than the short command timeout.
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
            await().atMost(Duration.ofSeconds(10)).ignoreExceptions().until(() -> redis.hasKey("inventory:ping") != null);
        }
    }

    @Test
    void secondReadWithinTheTtlComesFromRedis() {
        UUID eventId = catalog.createEvent("Concert").id();
        catalog.createCategory(eventId, "CAT 1", 10, 150_000);
        double hits = count("hit");
        double misses = count("miss");

        assertThat(get(eventId)).hasStatusOk();
        assertThat(get(eventId)).hasStatusOk();

        assertThat(count("miss")).isEqualTo(misses + 1);
        assertThat(count("hit")).isEqualTo(hits + 1);
        assertThat(redis.getExpire("inventory:categories:" + eventId)).isPositive();
    }

    @Test
    void countCanBeOldUntilTheTtlRunsOut() {
        UUID eventId = catalog.createEvent("Concert").id();
        UUID categoryId = catalog.createCategory(eventId, "CAT 1", 10, 150_000).id();
        assertThat(get(eventId)).bodyJson().extractingPath("$[0].available").isEqualTo(10);

        assertThat(holds.hold(UUID.randomUUID(), categoryId, 3).status()).isEqualTo(HoldStatus.HELD);

        assertThat(get(eventId)).bodyJson().extractingPath("$[0].available").isEqualTo(10);
        await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(100)).untilAsserted(() ->
                assertThat(get(eventId)).bodyJson().extractingPath("$[0].available").isEqualTo(7));
    }

    @Test
    void addingACategoryShowsAtOnce() {
        UUID eventId = catalog.createEvent("Concert").id();
        assertThat(post("/admin/events/" + eventId + "/categories", "{\"name\":\"CAT 1\",\"total\":10,\"price\":150000}"))
                .hasStatus(HttpStatus.CREATED);
        assertThat(get(eventId)).bodyJson().extractingPath("$.length()").isEqualTo(1);

        assertThat(post("/admin/events/" + eventId + "/categories", "{\"name\":\"CAT 2\",\"total\":5,\"price\":90000}"))
                .hasStatus(HttpStatus.CREATED);

        assertThat(get(eventId)).bodyJson().extractingPath("$.length()").isEqualTo(2);
    }

    @Test
    void unknownEventIsNotCached() {
        UUID unknown = UUID.randomUUID();

        assertThat(get(unknown)).hasStatus(HttpStatus.NOT_FOUND);

        assertThat(redis.hasKey("inventory:categories:" + unknown)).isFalse();
    }

    @Test
    void pageStillAnswersFromTheDatabaseWhenRedisIsUnreachable() {
        UUID eventId = catalog.createEvent("Concert").id();
        catalog.createCategory(eventId, "CAT 1", 10, 150_000);
        double errors = count("error");

        pauseRedis();

        assertThat(get(eventId)).hasStatusOk();
        assertThat(get(eventId)).bodyJson().extractingPath("$[0].available").isEqualTo(10);
        assertThat(count("error")).isGreaterThan(errors);
    }

    @Test
    void holdsDoNotNeedRedis() {
        UUID eventId = catalog.createEvent("Concert").id();
        UUID categoryId = catalog.createCategory(eventId, "CAT 1", 10, 150_000).id();
        UUID orderId = UUID.randomUUID();
        double errors = count("error");

        pauseRedis();

        assertThat(holds.hold(orderId, categoryId, 2).status()).isEqualTo(HoldStatus.HELD);
        assertThat(holds.confirm(orderId)).isEqualTo(Holds.ConfirmResult.CONFIRMED);
        assertThat(holds.hold(UUID.randomUUID(), categoryId, 1).status()).isEqualTo(HoldStatus.HELD);
        assertThat(catalog.category(categoryId).orElseThrow().available()).isEqualTo(7);
        assertThat(count("error")).isEqualTo(errors);
    }

    /** A paused container keeps its port but never answers, which is the slow-Redis case the command timeout guards. */
    private void pauseRedis() {
        redisContainer.getDockerClient().pauseContainerCmd(redisContainer.getContainerId()).exec();
        paused = true;
    }

    private double count(String outcome) {
        var counter = registry.find("inventory.category_cache").tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    private MvcTestResult get(UUID eventId) {
        return mvc.get().uri("/events/" + eventId + "/categories").exchange();
    }

    private MvcTestResult post(String uri, String json) {
        return mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }
}
