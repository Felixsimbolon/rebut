package io.github.felixsimbolon.rebut.identity.account;

import io.github.felixsimbolon.rebut.identity.IdentityProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Caps sign ups per client address, because accounts are what gets a buyer into the queue. The counts live in
 * memory, per instance, and start over with the service.
 */
@Component
public class SignUpLimiter {

    private static final int MAX_KEYS = 10_000;

    private final Clock clock;
    private final int max;
    private final Duration window;
    private final Map<String, Deque<Instant>> attempts = new ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    public SignUpLimiter(Clock clock, IdentityProperties properties) {
        this(clock, properties.signup().maxPerAddress(), properties.signup().window());
    }

    public SignUpLimiter(Clock clock, int max, Duration window) {
        this.clock = clock;
        this.max = max;
        this.window = window;
    }

    /** Counts this attempt and returns 0, or returns the seconds to wait without counting it. */
    public long tryAcquire(String address) {
        if (attempts.size() > MAX_KEYS) {
            prune();
        }
        long[] wait = new long[1];
        // Counted and checked inside compute, so parallel sign ups cannot all pass on the same count.
        attempts.compute(address, (key, known) -> {
            Deque<Instant> times = known == null ? new ArrayDeque<>() : known;
            Instant now = Instant.now(clock);
            expire(times, now);
            if (times.size() < max) {
                times.addLast(now);
            } else {
                Instant frees = times.isEmpty() ? now.plus(window) : times.peekFirst().plus(window);
                wait[0] = Math.max(1, Duration.between(now, frees).toSeconds() + 1);
            }
            return times;
        });
        return wait[0];
    }

    private void expire(Deque<Instant> times, Instant now) {
        Instant oldest = now.minus(window);
        while (!times.isEmpty() && times.peekFirst().isBefore(oldest)) {
            times.pollFirst();
        }
    }

    private void prune() {
        Instant now = Instant.now(clock);
        for (String key : attempts.keySet()) {
            attempts.computeIfPresent(key, (k, times) -> {
                expire(times, now);
                return times.isEmpty() ? null : times;
            });
        }
    }
}
