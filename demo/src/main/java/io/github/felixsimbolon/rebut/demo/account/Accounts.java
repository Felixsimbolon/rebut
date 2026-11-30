package io.github.felixsimbolon.rebut.demo.account;

import java.util.Optional;
import java.util.UUID;

/** Where accounts are kept. The demo has its own database for them and reads no other service's. */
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
