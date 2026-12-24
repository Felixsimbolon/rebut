package io.github.felixsimbolon.rebut.identity.account;

import java.util.Optional;
import java.util.UUID;

/** Where accounts are kept. */
public interface Accounts {

    /** Raised when the username is already in use, including by an insert that raced this one. */
    class UsernameTaken extends RuntimeException {

        public UsernameTaken(String username) {
            super("The username " + username + " is taken");
        }
    }

    Optional<Account> byUsername(String username);

    Optional<Account> byId(UUID id);

    Account add(Account account);
}
