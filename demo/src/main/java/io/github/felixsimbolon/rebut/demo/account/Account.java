package io.github.felixsimbolon.rebut.demo.account;

import java.time.Instant;
import java.util.UUID;

/** One row of the users table. {@code email} is null when the person gave none. */
public record Account(UUID id, String username, String passwordHash, String email, String role, Instant createdAt) {

    public static final String USER = "USER";
    public static final String ADMIN = "ADMIN";
}
