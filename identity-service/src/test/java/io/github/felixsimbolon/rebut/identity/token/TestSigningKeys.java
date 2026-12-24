package io.github.felixsimbolon.rebut.identity.token;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** The signing keys in a list, with the same one-active-key rule as the table's index. */
public class TestSigningKeys implements SigningKeyStore {

    private final List<StoredKey> rows = new ArrayList<>();

    @Override
    public synchronized Optional<StoredKey> active() {
        return rows.stream().filter(StoredKey::active).findFirst();
    }

    @Override
    public synchronized List<StoredKey> published(Instant retiredAfter) {
        return rows.stream().filter(k -> k.active() || k.retiredAt().isAfter(retiredAfter))
                .sorted(Comparator.comparing(StoredKey::createdAt).reversed()).toList();
    }

    @Override
    public synchronized boolean insertActive(StoredKey key) {
        if (active().isPresent()) {
            return false;
        }
        return rows.add(key);
    }

    @Override
    public synchronized boolean retire(String kid, Instant at) {
        for (int i = 0; i < rows.size(); i++) {
            StoredKey key = rows.get(i);
            if (key.kid().equals(kid) && key.active()) {
                rows.set(i, new StoredKey(kid, key.privateKey(), key.publicKey(), key.createdAt(), at));
                return true;
            }
        }
        return false;
    }

    @Override
    public synchronized boolean delete(String kid) {
        return rows.removeIf(k -> k.kid().equals(kid));
    }

    @Override
    public synchronized int deleteRetiredBefore(Instant cutoff) {
        int before = rows.size();
        rows.removeIf(k -> !k.active() && k.retiredAt().isBefore(cutoff));
        return before - rows.size();
    }

    public synchronized int size() {
        return rows.size();
    }
}
