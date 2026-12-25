package io.github.felixsimbolon.rebut.identity.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class LoginLimiterTests {

    /** A clock the test moves by hand. */
    private static final class Moving extends Clock {

        Instant now = Instant.parse("2026-11-30T10:00:00Z");

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final Moving clock = new Moving();
    private final LoginLimiter limiter = new LoginLimiter(clock, new TestAttemptLog());

    @Test
    void aUsernameIsLockedAfterFiveWrongTriesAndFreeAgainAfterTheWindow() {
        for (int i = 0; i < LoginLimiter.MAX_FAILS_PER_USERNAME; i++) {
            assertThat(limiter.waitSeconds("alice", "10.0.0." + i)).isZero();
            limiter.failed("alice", "10.0.0." + i);
        }

        assertThat(limiter.waitSeconds("alice", "10.9.9.9")).isPositive();
        assertThat(limiter.waitSeconds("bob", "10.9.9.9")).isZero();

        clock.now = clock.now.plus(LoginLimiter.WINDOW).plusSeconds(1);
        assertThat(limiter.waitSeconds("alice", "10.9.9.9")).isZero();
    }

    @Test
    void oneAddressTryingManyNamesIsStoppedToo() {
        for (int i = 0; i < LoginLimiter.MAX_FAILS_PER_ADDRESS; i++) {
            limiter.failed("user" + i, "192.0.2.7");
        }

        assertThat(limiter.waitSeconds("someone-new", "192.0.2.7")).isPositive();
        assertThat(limiter.waitSeconds("someone-new", "192.0.2.8")).isZero();
    }

    @Test
    void aGoodLoginClearsTheCountOfThatName() {
        for (int i = 0; i < LoginLimiter.MAX_FAILS_PER_USERNAME - 1; i++) {
            limiter.failed("alice", "10.0.0.1");
        }
        limiter.succeeded("alice");
        limiter.failed("alice", "10.0.0.1");

        assertThat(limiter.waitSeconds("alice", "10.0.0.2")).isZero();
    }

    @Test
    void twoInstancesCountTheSameFailures() {
        AttemptLog shared = new TestAttemptLog();
        LoginLimiter first = new LoginLimiter(clock, shared);
        LoginLimiter second = new LoginLimiter(clock, shared);

        for (int i = 0; i < LoginLimiter.MAX_FAILS_PER_USERNAME; i++) {
            (i % 2 == 0 ? first : second).failed("alice", "10.0.0." + i);
        }

        assertThat(first.waitSeconds("alice", "10.9.9.9")).isPositive();
        assertThat(second.waitSeconds("alice", "10.9.9.9")).isPositive();
    }

    @Test
    void theWaitCountsDownToTheOldestFailureLeavingTheWindow() {
        for (int i = 0; i < LoginLimiter.MAX_FAILS_PER_USERNAME; i++) {
            limiter.failed("alice", "10.0.0.1");
        }
        clock.now = clock.now.plus(Duration.ofMinutes(9));

        assertThat(limiter.waitSeconds("alice", "10.0.0.2")).isBetween(55L, 65L);
    }
}
