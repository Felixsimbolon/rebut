package io.github.felixsimbolon.rebut.identity.account;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** The accounts in a map, so the security tests need no database. The unique rule is the same as the table's. */
public class TestAccounts implements Accounts {

    public final Map<String, Account> byName = new ConcurrentHashMap<>();

    @Override
    public Optional<Account> byUsername(String username) {
        return Optional.ofNullable(byName.get(username));
    }

    @Override
    public Optional<Account> byId(UUID id) {
        return byName.values().stream().filter(a -> a.id().equals(id)).findFirst();
    }

    @Override
    public Account add(Account account) {
        if (byName.putIfAbsent(account.username(), account) != null) {
            throw new UsernameTaken(account.username());
        }
        return account;
    }
}
