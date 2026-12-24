package io.github.felixsimbolon.rebut.demo.identity;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * One login's tokens, kept in the server session and never sent to the browser. A refresh token works once and a
 * second use revokes the whole login, so every refresh of a session goes through this one object, one at a time.
 */
public final class SessionTokens implements AccessToken {

    private final IdentityClient identity;
    private final Clock clock;
    private final Duration margin;
    private String access;
    private Instant expiresAt;
    private String refresh;
    private boolean closed;

    public SessionTokens(IdentityClient identity, Clock clock, Duration margin, IdentityClient.Grant grant) {
        this.identity = identity;
        this.clock = clock;
        this.margin = margin;
        keep(grant);
    }

    /** The access token, replaced first when it is about to expire. */
    @Override
    public synchronized String value() throws IOException, InterruptedException {
        if (closed || clock.instant().isBefore(expiresAt.minus(margin))) {
            return access;
        }
        IdentityClient.Answer answer;
        try {
            answer = identity.refresh(refresh);
        } catch (IOException e) {
            if (clock.instant().isBefore(expiresAt)) {
                return access;
            }
            throw e;
        }
        if (answer.grant() != null) {
            keep(answer.grant());
        } else if (answer.status() == 401) {
            throw new SessionExpired();
        } else if (!clock.instant().isBefore(expiresAt)) {
            throw new IOException("Identity answered " + answer.status());
        }
        return access;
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
