package io.github.felixsimbolon.rebut.demo.identity;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Tokens for the buyers that have no account: the rush's simulated buyers and bots, and the rush page's tab. Each is
 * kept until close to its expiry, and a rush asks for its buyers' tokens in batches before it starts.
 */
@Component
public class SimTokens {

    static final int BATCH = 500;

    private record Cached(String token, Instant usableUntil) {
    }

    private final IdentityClient identity;
    private final IdentityProperties properties;
    private final Clock clock;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public SimTokens(IdentityClient identity, IdentityProperties properties, Clock clock) {
        this.identity = identity;
        this.properties = properties;
        this.clock = clock;
    }

    public AccessToken of(String subject) {
        return () -> token(subject);
    }

    public String token(String subject) throws IOException, InterruptedException {
        Cached cached = cache.get(subject);
        if (cached != null && clock.instant().isBefore(cached.usableUntil())) {
            return cached.token();
        }
        String minted = mint(List.of(subject)).get(subject);
        if (minted == null) {
            throw new IOException("Identity did not mint a token for " + subject);
        }
        return minted;
    }

    public void prefetch(List<String> subjects) throws IOException, InterruptedException {
        for (int from = 0; from < subjects.size(); from += BATCH) {
            mint(subjects.subList(from, Math.min(from + BATCH, subjects.size())));
        }
    }

    private Map<String, String> mint(List<String> subjects) throws IOException, InterruptedException {
        IdentityClient.Minted minted = identity.mint(subjects);
        Instant now = clock.instant();
        cache.values().removeIf(cached -> !now.isBefore(cached.usableUntil()));
        Instant usableUntil = minted.expiresAt().minus(properties.refreshMargin());
        minted.tokens().forEach((subject, token) -> cache.put(subject, new Cached(token, usableUntil)));
        return minted.tokens();
    }
}
