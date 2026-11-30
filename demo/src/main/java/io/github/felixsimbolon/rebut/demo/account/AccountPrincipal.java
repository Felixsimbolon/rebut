package io.github.felixsimbolon.rebut.demo.account;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

/** The logged-in person as the session keeps them. {@link #withoutHash()} is what goes into the session. */
public record AccountPrincipal(UUID id, String username, String email, String role, String passwordHash) implements UserDetails {

    public static AccountPrincipal of(Account account) {
        return new AccountPrincipal(account.id(), account.username(), account.email(), account.role(), account.passwordHash());
    }

    /** What the gateway sees in X-Buyer-Id: stable per account, and never a username, which can be public. */
    public String buyerId() {
        return "user-" + id;
    }

    public AccountPrincipal withoutHash() {
        return new AccountPrincipal(id, username, email, role, null);
    }

    public boolean admin() {
        return Account.ADMIN.equals(role);
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_" + role));
    }

    @Override
    public String getPassword() {
        return passwordHash;
    }

    @Override
    public String getUsername() {
        return username;
    }
}
