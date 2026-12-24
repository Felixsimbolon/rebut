package io.github.felixsimbolon.rebut.demo.account;

import io.github.felixsimbolon.rebut.demo.identity.IdentityClient;
import java.util.UUID;

/** Identity's answers as the demo's tests need them. */
final class TestGrants {

    static final String ACCESS = "access-token-kept-on-the-server";
    static final String REFRESH = "refresh-token-kept-on-the-server";

    private TestGrants() {
    }

    static IdentityClient.Account account(String username, String role) {
        return new IdentityClient.Account(UUID.nameUUIDFromBytes(username.getBytes()), username,
                username + "@example.com", role);
    }

    static IdentityClient.Grant grant(IdentityClient.Account account) {
        return new IdentityClient.Grant(ACCESS, 900, REFRESH, account);
    }

    static IdentityClient.Answer accepted(int status, String username, String role) {
        return new IdentityClient.Answer(status, grant(account(username, role)), null, null);
    }

    static IdentityClient.Answer refused(int status, String message, Long retryAfter) {
        return new IdentityClient.Answer(status, null, message, retryAfter);
    }
}
