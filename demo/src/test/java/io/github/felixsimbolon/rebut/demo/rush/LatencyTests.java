package io.github.felixsimbolon.rebut.demo.rush;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class LatencyTests {

    private static void record(Latency latency, long millis) {
        latency.record(millis * 1_000_000);
    }

    @Test
    void anEmptyRecorderHasACountOfZeroAndNoNumbers() {
        assertThat(new Latency().view()).isEqualTo(new Latency.View(0, null, null, null));
    }

    @Test
    void smallValuesAreExact() {
        Latency latency = new Latency();
        for (long millis = 1; millis <= 20; millis++) {
            record(latency, millis);
        }

        assertThat(latency.view()).isEqualTo(new Latency.View(20, 10L, 19L, 20L));
    }

    @Test
    void largerValuesAreWithinTheBucketWidthAndMaxIsExact() {
        Latency latency = new Latency();
        for (long millis = 100; millis <= 10_000; millis += 100) {
            record(latency, millis);
        }

        Latency.View view = latency.view();
        assertThat(view.count()).isEqualTo(100);
        assertThat(view.p50()).isCloseTo(5000L, within(5000L * 5 / 100));
        assertThat(view.p95()).isCloseTo(9500L, within(9500L * 5 / 100));
        assertThat(view.max()).isEqualTo(10_000L);
    }

    @Test
    void oneSampleGivesItselfForEveryNumber() {
        Latency latency = new Latency();
        record(latency, 1234);

        assertThat(latency.view()).isEqualTo(new Latency.View(1, 1234L, 1234L, 1234L));
    }

    @Test
    void aTimeoutLongerThanTheCapIsKeptAtTheCap() {
        Latency latency = new Latency();
        latency.record(TimeUnit.HOURS.toNanos(2));

        assertThat(latency.view().max()).isEqualTo(600_000L);
    }

    @Test
    void aNewRecorderStartsFromZeroLikeANewRush() {
        Latency first = new Latency();
        record(first, 50);
        Latency second = new Latency();

        assertThat(first.view().count()).isEqualTo(1);
        assertThat(second.view().count()).isZero();
    }

    @Test
    void manyThreadsRecordingAtOnceLoseNothing() throws Exception {
        Latency latency = new Latency();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 5000; i++) {
                int millis = i % 200;
                pool.submit(() -> record(latency, millis));
            }
        }

        assertThat(latency.view().count()).isEqualTo(5000);
        assertThat(latency.view().max()).isEqualTo(199L);
    }
}
