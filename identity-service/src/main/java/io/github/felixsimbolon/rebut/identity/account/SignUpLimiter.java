package io.github.felixsimbolon.rebut.identity.account;

import io.github.felixsimbolon.rebut.identity.IdentityProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Caps sign ups per client address, because accounts are what gets a buyer into the queue. The counts are in the
 * {@link AttemptLog}, shared by every instance.
 */
@Component
public class SignUpLimiter {

    private final Clock clock;
    private final int max;
    private final Duration window;
    private final AttemptLog attempts;

    @org.springframework.beans.factory.annotation.Autowired
    public SignUpLimiter(Clock clock, IdentityProperties properties, AttemptLog attempts) {
        this(clock, properties.signup().maxPerAddress(), properties.signup().window(), attempts);
    }

    public SignUpLimiter(Clock clock, int max, Duration window, AttemptLog attempts) {
        this.clock = clock;
        this.max = max;
        this.window = window;
        this.attempts = attempts;
    }

    /** Counts this attempt and returns 0, or returns the seconds to wait without counting it. */
    public long tryAcquire(String address) {
        String key = "signup-address:" + address;
        // Counted and added alone, so parallel sign ups, on one instance or two, cannot all pass on the same count.
        return attempts.alone(key, () -> {
            Instant now = Instant.now(clock);
            List<Instant> made = attempts.since(key, now.minus(window));
            if (made.size() < max) {
                attempts.add(key, now);
                return 0L;
            }
            Instant frees = made.isEmpty() ? now.plus(window) : made.getFirst().plus(window);
            return Math.max(1, Duration.between(now, frees).toSeconds() + 1);
        });
    }
}
