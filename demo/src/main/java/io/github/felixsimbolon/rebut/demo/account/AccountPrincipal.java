package io.github.felixsimbolon.rebut.demo.account;

import io.github.felixsimbolon.rebut.demo.identity.SessionTokens;
import java.security.Principal;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/** The logged-in person as the session keeps them: who identity said they are, and their tokens. */
public record AccountPrincipal(UUID id, String username, String email, String role, SessionTokens tokens)
        implements Principal {

    private static final String ADMIN = "ADMIN";

    /** The subject of the account's tokens, which is what the gateway takes as the buyer id. */
    public String buyerId() {
        return "user-" + id;
    }

    public boolean admin() {
        return ADMIN.equals(role);
    }

    public Collection<GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_" + role));
    }

    @Override
    public String getName() {
        return username;
    }
}
