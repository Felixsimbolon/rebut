package io.github.felixsimbolon.rebut.order.stock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.order.OrderTest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** The reconciliation against a real Redis and Postgres, with Inventory's answers scripted. Needs Docker. */
@OrderTest
@TestPropertySource(properties = {
        "order.stock-gate.enabled=true",
        "order.stock-gate.reconcile-interval=1h",
        // Loose on purpose: a loaded machine can stall a plain GET past 300 ms, and no test here needs Redis to time out.
        "order.stock-gate.redis-timeout=3s"
})
@Import(StockReconcilerRedisTests.ScriptedInventory.class)
class StockReconcilerRedisTests {

    private static final UUID CATEGORY = UUID.fromString("00000000-0000-7000-8000-000000000001");

    static class FakeInventory implements InventoryStock {

        final Map<UUID, Long> available = new ConcurrentHashMap<>();

        @Override
        public OptionalLong available(UUID categoryId) {
            Long value = available.get(categoryId);
            return value == null ? OptionalLong.empty() : OptionalLong.of(value);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ScriptedInventory {

        @Bean
        @Primary
        FakeInventory fakeInventory() {
            return new FakeInventory();
        }
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    FakeInventory inventory;

    @Autowired
    StockReconciler reconciler;

    @BeforeEach
    void empty() {
        jdbc.sql("TRUNCATE resale_purchase, listing, ticket_transfer, ticket, orders, outbox, inbox").update();
        inventory.available.clear();
        await().atMost(Duration.ofSeconds(10)).ignoreExceptions().until(() -> {
            try (var connection = redis.getRequiredConnectionFactory().getConnection()) {
                connection.serverCommands().flushAll();
            }
            return true;
        });
    }

    private void tick() {
        redis.delete("stock:reconcile");
        reconciler.tick();
    }

    private Long counter() {
        String value = redis.opsForValue().get("stock:category:" + CATEGORY);
        return value == null ? null : Long.parseLong(value);
    }

    private void post(String buyer, String key, int quantity) {
        var result = mvc.post().uri("/orders")
                .header("X-Buyer-Id", buyer)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(("{\"categoryId\":\"" + CATEGORY + "\",\"quantity\":" + quantity + "}")
                        .getBytes(StandardCharsets.UTF_8))
                .exchange();
        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
    }

    @Test
    void anOrderPassedBecauseThereWasNoCounterIsFollowedByAFillFromInventory() {
        inventory.available.put(CATEGORY, 10L);

        post("alice", "key-1", 2);
        assertThat(counter()).isNull();
        tick();

        assertThat(counter()).isEqualTo(10);
        post("bob", "key-1", 3);
        assertThat(counter()).isEqualTo(7);
    }

    @Test
    void raisesALowCounterAndSubtractsPendingOrdersThatTookFromIt() {
        inventory.available.put(CATEGORY, 10L);
        redis.opsForValue().set("stock:category:" + CATEGORY, "5");
        redis.opsForSet().add("stock:categories", CATEGORY.toString());
        post("alice", "key-1", 2);
        assertThat(counter()).isEqualTo(3);

        tick();

        // Inventory has not seen alice's 2 tickets yet, so 10 - 2.
        assertThat(counter()).isEqualTo(8);
    }

    @Test
    void lowersAHighCounterOnlyWhenNoOrderIsPending() {
        inventory.available.put(CATEGORY, 4L);
        redis.opsForValue().set("stock:category:" + CATEGORY, "9");
        redis.opsForSet().add("stock:categories", CATEGORY.toString());

        tick();
        assertThat(counter()).isEqualTo(4);

        redis.opsForValue().set("stock:category:" + CATEGORY, "9");
        post("alice", "key-1", 1);
        assertThat(counter()).isEqualTo(8);
        tick();
        assertThat(counter()).isEqualTo(8);
    }

    @Test
    void aSecondInstanceInTheSameIntervalDoesNothing() {
        inventory.available.put(CATEGORY, 10L);
        redis.opsForValue().set("stock:category:" + CATEGORY, "5");
        redis.opsForSet().add("stock:categories", CATEGORY.toString());
        tick();
        assertThat(counter()).isEqualTo(10);

        redis.opsForValue().set("stock:category:" + CATEGORY, "5");
        reconciler.tick();

        assertThat(counter()).isEqualTo(5);
    }

    @Test
    void aCategoryInventoryDoesNotKnowIsDropped() {
        redis.opsForValue().set("stock:category:" + CATEGORY, "5");
        redis.opsForSet().add("stock:categories", CATEGORY.toString());

        tick();

        assertThat(counter()).isNull();
        assertThat(redis.opsForSet().members("stock:categories")).isEmpty();
    }
}
