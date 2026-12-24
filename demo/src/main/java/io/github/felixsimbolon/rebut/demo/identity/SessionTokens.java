package io.github.felixsimbolon.rebut.demo.identity;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * One login's tokens, kept in the server session and never sent to the browser. A refresh token works once and a
 * second use revokes the whole login, so refreshing is single-flight per session: this object is the only holder of
 * its session's tokens, and requests that arrive while one refreshes wait for it and take its result.
 */
public final class SessionTokens implements AccessToken {

    private final IdentityClient identity;
    private final Clock clock;
    private final Duration margin;
    private String access;
    private Instant expiresAt;
    private String refresh;
    private boolean closed;
    private boolean refused;
    /** Why the last refresh failed, or null when it did not. */
    private IOException failure;
    /** Refreshes that have ended. Read before taking the lock, so a request can tell one ended while it waited. */
    private volatile int finished;

    public SessionTokens(IdentityClient identity, Clock clock, Duration margin, IdentityClient.Grant grant) {
        this.identity = identity;
        this.clock = clock;
        this.margin = margin;
        keep(grant);
    }

    /** The access token, replaced first when it is about to expire. */
    @Override
    public String value() throws IOException, InterruptedException {
        int seen = finished;
        synchronized (this) {
            if (refused) {
                throw new SessionExpired();
            }
            if (closed || clock.instant().isBefore(expiresAt.minus(margin))) {
                return access;
            }
            // A failed refresh that ended while this request waited is its answer too. Asking again at once could
            // present a token identity had already used before the answer got lost, which ends the whole login.
            if (finished == seen) {
                refresh();
                finished++;
            }
            if (failure != null && !clock.instant().isBefore(expiresAt)) {
                throw new IOException(failure.getMessage(), failure);
            }
            return access;
        }
    }

    private void refresh() throws InterruptedException {
        try {
            IdentityClient.Answer answer = identity.refresh(refresh);
            if (answer.grant() != null) {
                keep(answer.grant());
                failure = null;
            } else if (answer.status() == 401) {
                refused = true;
                throw new SessionExpired();
            } else {
                failure = new IOException("Identity answered " + answer.status());
            }
        } catch (IOException e) {
            failure = e;
        }
    }

    /**
     * For log out: no more refreshing, and the refresh token to revoke. Orders still being followed can use the last
     * access token until it expires.
     */
    public synchronized String close() {
        closed = true;
        return refresh;
    }

    private void keep(IdentityClient.Grant grant) {
        access = grant.accessToken();
        refresh = grant.refreshToken();
        expiresAt = clock.instant().plusSeconds(grant.expiresIn());
    }

    @Override
    public String toString() {
        return "SessionTokens[redacted]";
    }
}
