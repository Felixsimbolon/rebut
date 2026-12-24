package io.github.felixsimbolon.rebut.identity.account;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Counts failed log ins per username and per client address, so a password cannot be guessed at full speed. The
 * counts live in memory and start over with the service. A locked username also keeps its real owner out for the
 * window, which is the price of not needing a store for this.
 */
public class LoginLimiter {

    /** Starting values that were not tuned from measurements. */
    public static final int MAX_FAILS_PER_USERNAME = 5;
    public static final int MAX_FAILS_PER_ADDRESS = 20;
    public static final Duration WINDOW = Duration.ofMinutes(10);
    private static final int MAX_KEYS = 10_000;

    private final Clock clock;
    private final Map<String, Deque<Instant>> fails = new ConcurrentHashMap<>();

    public LoginLimiter(Clock clock) {
        this.clock = clock;
    }

    /** Seconds the caller must wait, or 0 when a try is allowed. */
    public long waitSeconds(String username, String address) {
        return Math.max(wait("u:" + username, MAX_FAILS_PER_USERNAME), wait("a:" + address, MAX_FAILS_PER_ADDRESS));
    }

    public void failed(String username, String address) {
        if (fails.size() > MAX_KEYS) {
            prune();
        }
        record("u:" + username);
        record("a:" + address);
    }

    public void succeeded(String username) {
        fails.remove("u:" + username);
    }

    private long wait(String key, int max) {
        Deque<Instant> times = fails.get(key);
        if (times == null) {
            return 0;
        }
        synchronized (times) {
            expire(times);
            if (times.size() < max) {
                return 0;
            }
            Instant frees = times.peekFirst().plus(WINDOW);
            return Math.max(1, Duration.between(Instant.now(clock), frees).toSeconds() + 1);
        }
    }

    private void record(String key) {
        Deque<Instant> times = fails.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (times) {
            expire(times);
            times.addLast(Instant.now(clock));
        }
    }

    private void expire(Deque<Instant> times) {
        Instant oldest = Instant.now(clock).minus(WINDOW);
        while (!times.isEmpty() && times.peekFirst().isBefore(oldest)) {
            times.pollFirst();
        }
    }

    private void prune() {
        fails.entrySet().removeIf(e -> {
            synchronized (e.getValue()) {
                expire(e.getValue());
                return e.getValue().isEmpty();
            }
        });
    }
}
