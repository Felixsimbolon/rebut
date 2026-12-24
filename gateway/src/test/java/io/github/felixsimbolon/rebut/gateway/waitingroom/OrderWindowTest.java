package io.github.felixsimbolon.rebut.gateway.waitingroom;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OrderWindowTest {

    @Test
    void aLatencyFallsInTheFirstBucketWhoseBoundItDoesNotPass() {
        assertThat(OrderWindow.bucketOf(0)).isZero();
        assertThat(OrderWindow.bucketOf(5)).isZero();
        assertThat(OrderWindow.bucketOf(6)).isEqualTo(1);
        assertThat(OrderWindow.bucketOf(60_000)).isEqualTo(OrderWindow.BOUNDS_MS.length - 1);
        assertThat(OrderWindow.bucketOf(60_001)).isEqualTo(OrderWindow.bucketCount() - 1);
    }

    @Test
    void p95IsTheBoundOfTheBucketHoldingTheNearestRank() {
        assertThat(window(Map.of(10L, 95L, 1000L, 5L), 0).p95Ms()).isEqualTo(10);
        assertThat(window(Map.of(10L, 94L, 1000L, 6L), 0).p95Ms()).isEqualTo(1000);
        assertThat(window(Map.of(300L, 1L), 0).p95Ms()).isEqualTo(300);
        assertThat(window(Map.of(90_000L, 1L), 0).p95Ms()).isEqualTo(60_001);
        assertThat(window(Map.of(), 0).p95Ms()).isZero();
    }

    /** Redis adds the instances' counts field by field; the p95 of the sum is not an average of their p95s. */
    @Test
    void countsFromTwoInstancesAddUpToOneP95() {
        OrderWindow fast = window(Map.of(25L, 90L), 0);
        OrderWindow slow = window(Map.of(2000L, 10L), 4);
        Map<String, Long> redis = new HashMap<>(fast.fields());
        slow.fields().forEach((field, count) -> redis.merge(field, count, Long::sum));
        Map<String, String> stored = new HashMap<>();
        redis.forEach((field, count) -> stored.put(field, Long.toString(count)));

        OrderWindow merged = OrderWindow.of(stored);

        assertThat(merged.samples()).isEqualTo(100);
        assertThat(merged.p95Ms()).isEqualTo(2000);
        assertThat(merged.errorShare()).isEqualTo(0.04);
    }

    private static OrderWindow window(Map<Long, Long> answersByLatency, long errors) {
        long[] buckets = new long[OrderWindow.bucketCount()];
        answersByLatency.forEach((latency, count) -> buckets[OrderWindow.bucketOf(latency)] += count);
        return new OrderWindow(buckets, errors);
    }
}
