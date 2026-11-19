package io.github.felixsimbolon.rebut.order.stock;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.order.stock.StockGate.Outcome;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class StockGateUnitTests {

    private static final UUID CATEGORY = UUID.fromString("00000000-0000-7000-8000-000000000001");

    private final FakeStockStore store = new FakeStockStore();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AtomicLong clock = new AtomicLong(1_000);

    private StockGate gate(boolean enabled) {
        StockGateProperties properties = new StockGateProperties(enabled, Duration.ofMinutes(10), Duration.ofMillis(500), 3,
                Duration.ofSeconds(2), Duration.ofSeconds(5), "http://inventory", Duration.ofSeconds(2));
        return new StockGate(properties, store, new StockGateMetrics(properties, registry),
                new FailureRun(3, Duration.ofSeconds(2), clock::get));
    }

    private double count(String name, String... tag) {
        var search = registry.find(name);
        if (tag.length == 2) {
            search = search.tag(tag[0], tag[1]);
        }
        var counter = search.counter();
        return counter == null ? -1 : counter.count();
    }

    @Test
    void offMeansNoRedisCallAndNoMetrics() {
        StockGate gate = gate(false);

        assertThat(gate.admit("alice", "key-1", CATEGORY, 2)).isEqualTo(Outcome.DISABLED);
        gate.giveBack(CATEGORY, 2);

        assertThat(store.calls).isZero();
        assertThat(count("order.stockgate.passed")).isEqualTo(-1);
        assertThat(Outcome.DISABLED.tookStock()).isFalse();
    }

    @Test
    void takesFromTheCounterAndPasses() {
        store.counters.put(CATEGORY, 5L);

        Outcome outcome = gate(true).admit("alice", "key-1", CATEGORY, 2);

        assertThat(outcome).isEqualTo(Outcome.PASSED);
        assertThat(outcome.tookStock()).isTrue();
        assertThat(store.counters.get(CATEGORY)).isEqualTo(3);
        assertThat(count("order.stockgate.passed")).isEqualTo(1);
    }

    @Test
    void turnsAwayWhenTheCounterIsTooLowAndLeavesItUntouched() {
        store.counters.put(CATEGORY, 1L);

        Outcome outcome = gate(true).admit("alice", "key-1", CATEGORY, 2);

        assertThat(outcome).isEqualTo(Outcome.TURNED_AWAY);
        assertThat(outcome.tookStock()).isFalse();
        assertThat(store.counters.get(CATEGORY)).isEqualTo(1);
        assertThat(count("order.stockgate.turned_away")).isEqualTo(1);
    }

    @Test
    void aRetryWithTheSameKeyDoesNotTakeTwice() {
        store.counters.put(CATEGORY, 5L);
        StockGate gate = gate(true);

        gate.admit("alice", "key-1", CATEGORY, 2);
        Outcome retry = gate.admit("alice", "key-1", CATEGORY, 2);

        assertThat(retry).isEqualTo(Outcome.KNOWN);
        assertThat(retry.tookStock()).isTrue();
        assertThat(store.counters.get(CATEGORY)).isEqualTo(3);
        assertThat(count("order.stockgate.passed")).isEqualTo(1);
    }

    @Test
    void aTurnedAwayBuyerMayPassOnRetryOnceTicketsAreBack() {
        store.counters.put(CATEGORY, 1L);
        StockGate gate = gate(true);

        assertThat(gate.admit("alice", "key-1", CATEGORY, 2)).isEqualTo(Outcome.TURNED_AWAY);
        gate.giveBack(CATEGORY, 3);

        assertThat(gate.admit("alice", "key-1", CATEGORY, 2)).isEqualTo(Outcome.PASSED);
    }

    @Test
    void aMissingCounterLetsTheBuyerThroughAndQueuesTheCategoryForFilling() {
        Outcome outcome = gate(true).admit("alice", "key-1", CATEGORY, 2);

        assertThat(outcome).isEqualTo(Outcome.SKIPPED);
        assertThat(outcome.tookStock()).isFalse();
        assertThat(store.categories).containsExactly(CATEGORY);
        assertThat(count("order.stockgate.skipped", "reason", "no_counter")).isEqualTo(1);
    }

    @Test
    void redisDownLetsTheBuyerThrough() {
        store.down = true;

        Outcome outcome = gate(true).admit("alice", "key-1", CATEGORY, 2);

        assertThat(outcome).isEqualTo(Outcome.SKIPPED);
        assertThat(outcome.tookStock()).isFalse();
        assertThat(count("order.stockgate.skipped", "reason", "redis_down")).isEqualTo(1);
    }

    @Test
    void aSlowCallLetsTheBuyerThroughToo() {
        store.down = true;
        store.timeouts = true;

        assertThat(gate(true).admit("alice", "key-1", CATEGORY, 2)).isEqualTo(Outcome.SKIPPED);
    }

    @Test
    void oneFailureIsNotAnOutageButThreeInARowStopTheCalls() {
        StockGate gate = gate(true);
        store.down = true;

        gate.admit("a", "1", CATEGORY, 1);
        clock.addAndGet(10);
        gate.admit("b", "1", CATEGORY, 1);
        clock.addAndGet(10);
        gate.admit("c", "1", CATEGORY, 1);
        int callsBefore = store.calls;
        gate.admit("d", "1", CATEGORY, 1);

        assertThat(callsBefore).isEqualTo(3);
        assertThat(store.calls).isEqualTo(3);
        assertThat(count("order.stockgate.skipped", "reason", "redis_down")).isEqualTo(4);
    }

    @Test
    void afterTheRetryIntervalRedisIsTriedAgain() {
        StockGate gate = gate(true);
        store.down = true;
        for (int i = 0; i < 3; i++) {
            gate.admit("a" + i, "1", CATEGORY, 1);
            clock.addAndGet(10);
        }
        store.down = false;
        store.counters.put(CATEGORY, 5L);
        clock.addAndGet(Duration.ofSeconds(3).toNanos());

        assertThat(gate.admit("late", "1", CATEGORY, 1)).isEqualTo(Outcome.PASSED);
    }

    @Test
    void giveBackAddsToAnExistingCounter() {
        store.counters.put(CATEGORY, 3L);

        gate(true).giveBack(CATEGORY, 2);

        assertThat(store.counters.get(CATEGORY)).isEqualTo(5);
        assertThat(count("order.stockgate.given_back")).isEqualTo(1);
    }

    @Test
    void giveBackWithoutACounterCreatesNone() {
        gate(true).giveBack(CATEGORY, 2);

        assertThat(store.counters).isEmpty();
        assertThat(count("order.stockgate.given_back")).isZero();
        assertThat(count("order.stockgate.give_back_failed")).isEqualTo(1);
    }

    @Test
    void giveBackNeverThrowsWhenRedisIsDown() {
        store.down = true;

        gate(true).giveBack(CATEGORY, 2);

        assertThat(count("order.stockgate.give_back_failed")).isEqualTo(1);
    }
}
