package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class StockGateOrderTests extends StockGateTestBase {

    @Autowired
    MeterRegistry registry;

    @Test
    void anOrderThatFitsTheCounterTakesItsTicketsAndIsMarked() {
        setCounter(CATEGORY, 5);

        MvcTestResult result = post("alice", "key-1", 2);

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        assertThat(counter(CATEGORY)).isEqualTo(3);
        assertThat(tookStock(orderIdOf(result))).isTrue();
        assertThat(count("outbox")).isEqualTo(1L);
    }

    @Test
    void anOrderForSeatsLeavesTheCounterAlone() {
        setCounter(CATEGORY, 0);

        MvcTestResult result = mvc.post().uri("/orders")
                .header("X-Buyer-Id", "alice")
                .header("Idempotency-Key", "key-seats")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"categoryId\":\"" + CATEGORY + "\",\"quantity\":2,\"bestAvailable\":true}")
                .exchange();

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        assertThat(counter(CATEGORY)).isZero();
        assertThat(tookStock(orderIdOf(result))).isFalse();
    }

    @Test
    void anOrderTheCounterCannotCoverIsTurnedAwayWithNoRowAndNoMessage() {
        setCounter(CATEGORY, 1);
        double before = turnedAway();

        MvcTestResult result = post("alice", "key-1", 2);

        assertThat(result).hasStatus(HttpStatus.CONFLICT);
        assertThat(result).bodyJson().extractingPath("$.orderStatus").isEqualTo("SOLD_OUT");
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo(409);
        assertThat(count("orders")).isZero();
        assertThat(count("outbox")).isZero();
        assertThat(counter(CATEGORY)).isEqualTo(1);
        assertThat(turnedAway()).isEqualTo(before + 1);
    }

    @Test
    void aRetryWithTheSameKeyDoesNotTakeTwice() {
        setCounter(CATEGORY, 5);
        UUID first = place("alice", "key-1", 2);

        MvcTestResult retry = post("alice", "key-1", 2);

        assertThat(retry).hasStatus(HttpStatus.ACCEPTED);
        assertThat(orderIdOf(retry)).isEqualTo(first);
        assertThat(counter(CATEGORY)).isEqualTo(3);
        assertThat(count("orders")).isEqualTo(1L);
    }

    @Test
    void aTurnedAwayBuyerCanPassWithTheSameKeyOnceTicketsAreBack() {
        setCounter(CATEGORY, 1);
        assertThat(post("alice", "key-1", 2)).hasStatus(HttpStatus.CONFLICT);

        setCounter(CATEGORY, 2);

        assertThat(post("alice", "key-1", 2)).hasStatus(HttpStatus.ACCEPTED);
        assertThat(counter(CATEGORY)).isZero();
    }

    @Test
    void aRetryWhoseMarkExpiredTakesAgainAndGivesTheExtraBackAtOnce() {
        setCounter(CATEGORY, 5);
        place("alice", "key-1", 2);
        // The mark is gone, as if its time had run out; the order row is still there.
        redis.delete(redis.keys("stock:key:*"));

        MvcTestResult retry = post("alice", "key-1", 2);

        assertThat(retry).hasStatus(HttpStatus.ACCEPTED);
        assertThat(counter(CATEGORY)).isEqualTo(3);
        assertThat(count("orders")).isEqualTo(1L);
    }

    @Test
    void theMarkHasATtlAndTheCounterHasNone() {
        setCounter(CATEGORY, 5);
        place("alice", "key-1", 1);

        assertThat(redis.getExpire(counterKey(CATEGORY))).isEqualTo(-1L);
        String mark = redis.keys("stock:key:*").iterator().next();
        assertThat(redis.getExpire(mark)).isPositive();
    }

    @Test
    void aMissingCounterLetsTheOrderThroughUnmarkedAndQueuesTheCategoryForFilling() {
        double skipped = skipped("no_counter");

        MvcTestResult result = post("alice", "key-1", 2);

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        assertThat(tookStock(orderIdOf(result))).isFalse();
        assertThat(counter(CATEGORY)).isNull();
        assertThat(redis.opsForSet().members("stock:categories")).containsExactly(CATEGORY.toString());
        assertThat(skipped("no_counter")).isEqualTo(skipped + 1);
    }

    @Test
    void redisNotAnsweringLetsTheOrderThrough() {
        setCounter(CATEGORY, 5);
        double skipped = skipped("redis_down");
        pauseRedis();

        MvcTestResult result = post("alice", "key-1", 2);

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        assertThat(tookStock(orderIdOf(result))).isFalse();
        assertThat(count("outbox")).isEqualTo(1L);
        assertThat(skipped("redis_down")).isEqualTo(skipped + 1);
    }

    private double turnedAway() {
        return registry.counter("order.stockgate.turned_away").count();
    }

    private double skipped(String reason) {
        return registry.counter("order.stockgate.skipped", "reason", reason).count();
    }
}
