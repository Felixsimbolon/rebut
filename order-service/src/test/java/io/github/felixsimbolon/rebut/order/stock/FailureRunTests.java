package io.github.felixsimbolon.rebut.order.stock;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class FailureRunTests {

    private final AtomicLong clock = new AtomicLong(1_000);
    private final FailureRun run = new FailureRun(3, Duration.ofNanos(500), clock::get);

    @Test
    void startsOpen() {
        assertThat(run.mayTry()).isTrue();
    }

    @Test
    void oneOrTwoFailuresDoNotSwitchRedisOff() {
        run.failure(tick());
        run.failure(tick());

        assertThat(run.mayTry()).isTrue();
    }

    @Test
    void threeFailuresInARowSwitchItOffUntilTheRetryIntervalPasses() {
        run.failure(tick());
        run.failure(tick());
        boolean switchedOff = run.failure(tick());

        assertThat(switchedOff).isTrue();
        assertThat(run.mayTry()).isFalse();
        clock.addAndGet(499);
        assertThat(run.mayTry()).isFalse();
        clock.addAndGet(2);
        assertThat(run.mayTry()).isTrue();
    }

    @Test
    void aSuccessResetsTheRun() {
        run.failure(tick());
        run.failure(tick());
        run.success();
        run.failure(tick());
        run.failure(tick());

        assertThat(run.mayTry()).isTrue();
    }

    @Test
    void callsInFlightTogetherCountAsOneIncident() {
        long startedTogether = tick();
        clock.addAndGet(10);
        for (int i = 0; i < 10; i++) {
            run.failure(startedTogether);
        }

        assertThat(run.mayTry()).isTrue();
    }

    private long tick() {
        return clock.incrementAndGet();
    }
}
