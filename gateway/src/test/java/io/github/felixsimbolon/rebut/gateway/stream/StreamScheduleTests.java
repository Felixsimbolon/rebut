package io.github.felixsimbolon.rebut.gateway.stream;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class StreamScheduleTests {

    private static final long SECOND = Duration.ofSeconds(1).toNanos();
    /** nanoTime may be negative or about to overflow; only differences count. */
    private static final long START = Long.MAX_VALUE - 10 * SECOND;

    private final StreamSchedule schedule = new StreamSchedule(START, Duration.ofSeconds(300), Duration.ofSeconds(15),
            Duration.ofSeconds(30));

    @Test
    void theNextWakeIsTheNearestOfHeartbeatQuietAndEnd() {
        assertThat(schedule.untilNext(START)).isEqualTo(15 * SECOND);

        schedule.wrote(START + 15 * SECOND);
        assertThat(schedule.untilNext(START + 15 * SECOND)).as("the quiet interval").isEqualTo(15 * SECOND);

        schedule.heard(START + 299 * SECOND);
        schedule.wrote(START + 299 * SECOND);
        assertThat(schedule.untilNext(START + 299 * SECOND)).as("the end").isEqualTo(SECOND);
        assertThat(schedule.untilNext(START + 301 * SECOND)).isZero();
    }

    @Test
    void eachDeadlineFallsDueOnTime() {
        assertThat(schedule.heartbeatDue(START + 14 * SECOND)).isFalse();
        assertThat(schedule.heartbeatDue(START + 15 * SECOND)).isTrue();
        assertThat(schedule.quietDue(START + 29 * SECOND)).isFalse();
        assertThat(schedule.quietDue(START + 30 * SECOND)).isTrue();
        assertThat(schedule.over(START + 299 * SECOND)).isFalse();
        assertThat(schedule.over(START + 300 * SECOND)).isTrue();
    }

    @Test
    void writingPutsOffTheHeartbeatButNotTheQuietInterval() {
        schedule.wrote(START + 20 * SECOND);

        assertThat(schedule.heartbeatDue(START + 30 * SECOND)).isFalse();
        assertThat(schedule.quietDue(START + 30 * SECOND)).isTrue();
    }
}
