package io.github.felixsimbolon.rebut.identity.account;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.identity.MovingClock;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class SignUpLimiterTests {

    private final MovingClock clock = new MovingClock();
    private final SignUpLimiter limiter = new SignUpLimiter(clock, 3, Duration.ofMinutes(10),
            new TestAttemptLog());

    @Test
    void anAddressIsStoppedAtTheLimitAndAnotherOneIsNot() {
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryAcquire("192.0.2.1")).isZero();
        }

        assertThat(limiter.tryAcquire("192.0.2.1")).isBetween(599L, 601L);
        assertThat(limiter.tryAcquire("192.0.2.2")).isZero();
    }

    @Test
    void twoInstancesAllowNoMoreThanOne() {
        AttemptLog shared = new TestAttemptLog();
        SignUpLimiter first = new SignUpLimiter(clock, 3, Duration.ofMinutes(10), shared);
        SignUpLimiter second = new SignUpLimiter(clock, 3, Duration.ofMinutes(10), shared);

        assertThat(first.tryAcquire("192.0.2.9")).isZero();
        assertThat(second.tryAcquire("192.0.2.9")).isZero();
        assertThat(first.tryAcquire("192.0.2.9")).isZero();
        assertThat(second.tryAcquire("192.0.2.9")).isPositive();
    }

    @Test
    void aRefusedAttemptDoesNotPushTheWaitFurtherOut() {
        for (int i = 0; i < 3; i++) {
            limiter.tryAcquire("192.0.2.1");
        }
        clock.advance(Duration.ofMinutes(9));
        assertThat(limiter.tryAcquire("192.0.2.1")).isBetween(59L, 61L);
        assertThat(limiter.tryAcquire("192.0.2.1")).isBetween(59L, 61L);

        clock.advance(Duration.ofMinutes(1).plusSeconds(1));
        assertThat(limiter.tryAcquire("192.0.2.1")).isZero();
    }
}
