package io.github.felixsimbolon.rebut.identity.account;

import java.time.Instant;
import java.util.UUID;

/** One row of the users table. {@code email} is null when the person gave none. */
public record Account(UUID id, String username, String passwordHash, String email, String role, Instant createdAt) {

    public static final String USER = "USER";
    public static final String ADMIN = "ADMIN";

    /** The {@code sub} of this account's tokens, which the gateway turns into X-Buyer-Id. Never the username, which can be public. */
    public String subject() {
        return "user-" + id;
    }
}
