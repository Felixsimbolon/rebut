package io.github.felixsimbolon.rebut.order.stock;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.order.stock.StockStore.Adjust;
import io.github.felixsimbolon.rebut.order.stock.StockStore.Take;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/** The Lua scripts run in a real Redis. Needs Docker. */
class RedisStockStoreTests {

    private static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:8.10.3")).withExposedPorts(6379);
    private static final Duration MARK = Duration.ofMinutes(10);

    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;
    private static RedisStockStore store;

    private final UUID category = UUID.randomUUID();

    @BeforeAll
    static void start() {
        REDIS.start();
        factory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
        redis.afterPropertiesSet();
        store = new RedisStockStore(redis);
    }

    @AfterAll
    static void stop() {
        factory.destroy();
        REDIS.stop();
    }

    @BeforeEach
    void empty() {
        try (var connection = factory.getConnection()) {
            connection.serverCommands().flushAll();
        }
    }

    @Test
    void takesThenTurnsAwayAndNeverLeavesTheCounterBelowZero() {
        store.fill(category, 3);

        assertThat(store.take("alice", "k1", category, 2, MARK)).isEqualTo(Take.PASSED);
        assertThat(store.take("bob", "k1", category, 2, MARK)).isEqualTo(Take.TURNED_AWAY);
        assertThat(store.counter(category)).hasValue(1);
        assertThat(store.take("carol", "k1", category, 1, MARK)).isEqualTo(Take.PASSED);
        assertThat(store.counter(category)).hasValue(0);
    }

    @Test
    void aKnownKeyTakesNothingAndATurnedAwayKeyIsNotRemembered() {
        store.fill(category, 3);

        assertThat(store.take("alice", "k1", category, 2, MARK)).isEqualTo(Take.PASSED);
        assertThat(store.take("alice", "k1", category, 2, MARK)).isEqualTo(Take.KNOWN);
        assertThat(store.counter(category)).hasValue(1);

        assertThat(store.take("bob", "k1", category, 2, MARK)).isEqualTo(Take.TURNED_AWAY);
        store.giveBack(category, 5);
        assertThat(store.take("bob", "k1", category, 2, MARK)).isEqualTo(Take.PASSED);
    }

    @Test
    void aMissingCounterIsReportedAndTheCategoryRemembered() {
        assertThat(store.take("alice", "k1", category, 2, MARK)).isEqualTo(Take.NO_COUNTER);

        assertThat(store.counter(category)).isEmpty();
        assertThat(store.categories()).containsExactly(category);
        assertThat(redis.keys("stock:key:*")).isEmpty();
    }

    @Test
    void giveBackCreatesNoCounterAndFillOnlyFillsOnce() {
        assertThat(store.giveBack(category, 2)).isFalse();
        assertThat(store.counter(category)).isEmpty();

        assertThat(store.fill(category, 4)).isTrue();
        assertThat(store.fill(category, 9)).isFalse();
        assertThat(store.giveBack(category, 2)).isTrue();
        assertThat(store.counter(category)).hasValue(6);
    }

    @Test
    void countersHaveNoTtlSoVolatileLruCannotEvictThemButMarksAndTheLockDo() {
        store.fill(category, 4);
        store.take("alice", "k1", category, 1, MARK);
        // The category set only exists once a take finds a category without a counter.
        assertThat(store.take("bob", "k1", UUID.randomUUID(), 1, MARK)).isEqualTo(Take.NO_COUNTER);
        store.claimReconcile(Duration.ofSeconds(5));

        assertThat(redis.getExpire("stock:category:" + category)).isEqualTo(-1L);
        assertThat(redis.getExpire("stock:categories")).isEqualTo(-1L);
        assertThat(redis.getExpire("stock:key:5:alice:k1")).isPositive();
        assertThat(redis.getExpire("stock:reconcile")).isPositive();
        assertThat(redis.keys("*")).allMatch(key -> key.startsWith("stock:"));
    }

    @Test
    void adjustAppliesADeltaAndCanRequireTheCounterToBeUnchanged() {
        store.fill(category, 6);

        assertThat(store.adjust(category, 5L, -4)).isEqualTo(Adjust.CHANGED);
        assertThat(store.adjust(category, 6L, -4)).isEqualTo(Adjust.APPLIED);
        assertThat(store.adjust(category, null, 3)).isEqualTo(Adjust.APPLIED);
        assertThat(store.counter(category)).hasValue(5);
        assertThat(store.adjust(UUID.randomUUID(), null, 3)).isEqualTo(Adjust.MISSING);
    }

    @Test
    void onlyOneCallerClaimsTheReconcileInterval() {
        assertThat(store.claimReconcile(Duration.ofSeconds(30))).isTrue();
        assertThat(store.claimReconcile(Duration.ofSeconds(30))).isFalse();
    }

    @Test
    void manyBuyersAtOnceTakeExactlyTheStock() throws Exception {
        store.fill(category, 50);
        List<Take> results = inParallel(200, i -> store.take("buyer-" + i, "key", category, 1, MARK));

        assertThat(results.stream().filter(take -> take == Take.PASSED)).hasSize(50);
        assertThat(results.stream().filter(take -> take == Take.TURNED_AWAY)).hasSize(150);
        assertThat(store.counter(category)).hasValue(0);
    }

    @Test
    void aRaiseKeepsEveryTakeThatLandsWhileItRuns() throws Exception {
        store.fill(category, 0);
        AtomicLong raised = new AtomicLong();
        List<Callable<Object>> work = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            int buyer = i;
            work.add(() -> store.take("buyer-" + buyer, "key", category, 1, MARK));
            work.add(() -> {
                if (store.adjust(category, null, 1) == Adjust.APPLIED) {
                    raised.incrementAndGet();
                }
                return null;
            });
        }
        long passed = runAll(work).stream().filter(result -> result == Take.PASSED).count();

        assertThat(store.counter(category)).hasValue(raised.get() - passed);
    }

    private <T> List<T> inParallel(int count, java.util.function.IntFunction<T> call) throws Exception {
        List<Callable<T>> work = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int index = i;
            work.add(() -> call.apply(index));
        }
        return runAll(work);
    }

    private static <T> List<T> runAll(List<Callable<T>> work) throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(32)) {
            List<T> results = new ArrayList<>();
            for (Future<T> future : pool.invokeAll(work)) {
                results.add(future.get());
            }
            return results;
        }
    }
}
