package io.github.felixsimbolon.rebut.identity.account;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Counts failed log ins per username and per client address, so a password cannot be guessed at full speed. The
 * counts are in the {@link AttemptLog}, shared by every instance. A locked username also keeps its real owner out for
 * the window.
 */
public class LoginLimiter {

    /** Starting values that were not tuned from measurements. */
    public static final int MAX_FAILS_PER_USERNAME = 5;
    public static final int MAX_FAILS_PER_ADDRESS = 20;
    public static final Duration WINDOW = Duration.ofMinutes(10);
    /** A name that was never an account can be any length; what is stored of it is this long at most. */
    private static final int MAX_KEY = 100;

    private final Clock clock;
    private final AttemptLog attempts;

    public LoginLimiter(Clock clock, AttemptLog attempts) {
        this.clock = clock;
        this.attempts = attempts;
    }

    /** Seconds the caller must wait, or 0 when a try is allowed. */
    public long waitSeconds(String username, String address) {
        return Math.max(wait(ofName(username), MAX_FAILS_PER_USERNAME), wait(ofAddress(address), MAX_FAILS_PER_ADDRESS));
    }

    public void failed(String username, String address) {
        Instant now = Instant.now(clock);
        attempts.add(ofName(username), now);
        attempts.add(ofAddress(address), now);
    }

    public void succeeded(String username) {
        attempts.clear(ofName(username));
    }

    private long wait(String key, int max) {
        Instant now = Instant.now(clock);
        List<Instant> fails = attempts.since(key, now.minus(WINDOW));
        if (fails.size() < max) {
            return 0;
        }
        Instant frees = fails.getFirst().plus(WINDOW);
        return Math.max(1, Duration.between(now, frees).toSeconds() + 1);
    }

    private static String ofName(String username) {
        String key = "login-name:" + username;
        return key.length() > MAX_KEY ? key.substring(0, MAX_KEY) : key;
    }

    private static String ofAddress(String address) {
        return "login-address:" + address;
    }
}
