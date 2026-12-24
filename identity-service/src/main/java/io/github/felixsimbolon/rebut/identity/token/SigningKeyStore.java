package io.github.felixsimbolon.rebut.identity.token;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface SigningKeyStore {

    Optional<StoredKey> active();

    /** The active key and every key retired after {@code retiredAfter}, newest first. */
    List<StoredKey> published(Instant retiredAfter);

    /** False when an active key already exists, also one another instance added a moment ago. */
    boolean insertActive(StoredKey key);

    /** False when that key is not the active one (any more). */
    boolean retire(String kid, Instant at);

    /** False when there is no key of that id. */
    boolean delete(String kid);

    int deleteRetiredBefore(Instant cutoff);
}
