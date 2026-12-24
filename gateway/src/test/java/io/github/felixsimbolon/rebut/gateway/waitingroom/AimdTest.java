package io.github.felixsimbolon.rebut.gateway.waitingroom;

import static io.github.felixsimbolon.rebut.gateway.waitingroom.Aimd.Direction.DOWN;
import static io.github.felixsimbolon.rebut.gateway.waitingroom.Aimd.Direction.KEEP;
import static io.github.felixsimbolon.rebut.gateway.waitingroom.Aimd.Direction.UP;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class AimdTest {

    private static final RoomSettings.Adaptive LIMITS =
            new RoomSettings.Adaptive(2, 20, Duration.ofMillis(500), 0.1);

    @Test
    void aGoodWindowAddsAStepUpToTheMaximum() {
        assertThat(next(10, window(100, 20, 0))).isEqualTo(new Aimd.Decision(13, UP));
        assertThat(next(19, window(100, 20, 0))).isEqualTo(new Aimd.Decision(20, UP));
        assertThat(next(20, window(100, 20, 0))).isEqualTo(new Aimd.Decision(20, KEEP));
    }

    @Test
    void exactlyOnTargetAndAtTheAllowedErrorShareIsStillGood() {
        assertThat(next(10, window(500, 20, 2))).isEqualTo(new Aimd.Decision(13, UP));
    }

    @Test
    void aSlowWindowHalvesTheRateDownToTheMinimum() {
        assertThat(next(17, window(750, 20, 0))).isEqualTo(new Aimd.Decision(8, DOWN));
        assertThat(next(3, window(750, 20, 0))).isEqualTo(new Aimd.Decision(2, DOWN));
        assertThat(next(2, window(750, 20, 0))).isEqualTo(new Aimd.Decision(2, KEEP));
    }

    @Test
    void tooManyFailuresHalveTheRateEvenWhenFast() {
        assertThat(next(10, window(10, 20, 3))).isEqualTo(new Aimd.Decision(5, DOWN));
    }

    @Test
    void tooFewOrdersDoNotRaiseTheRateButBadOnesStillLowerIt() {
        assertThat(next(10, window(100, 4, 0))).isEqualTo(new Aimd.Decision(10, KEEP));
        assertThat(next(10, window(100, 5, 0))).isEqualTo(new Aimd.Decision(13, UP));
        assertThat(next(10, window(750, 1, 0))).isEqualTo(new Aimd.Decision(5, DOWN));
    }

    @Test
    void aWindowWithNoOrdersChangesNothing() {
        assertThat(next(10, window(100, 0, 0))).isEqualTo(new Aimd.Decision(10, KEEP));
    }

    private static Aimd.Decision next(int rate, OrderWindow window) {
        return Aimd.next(rate, LIMITS, window, 3, 5);
    }

    private static OrderWindow window(long latencyMs, long orders, long errors) {
        long[] buckets = new long[OrderWindow.bucketCount()];
        buckets[OrderWindow.bucketOf(latencyMs)] = orders;
        return new OrderWindow(buckets, errors);
    }
}
