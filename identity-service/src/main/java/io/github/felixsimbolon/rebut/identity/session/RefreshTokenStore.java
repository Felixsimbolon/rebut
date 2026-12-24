package io.github.felixsimbolon.rebut.identity.session;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Refresh tokens are known here only by their SHA-256 hash. */
public interface RefreshTokenStore {

    record Family(UUID userId, boolean revoked) {
    }

    record Token(Instant expiresAt, boolean used) {
    }

    void createFamily(UUID familyId, UUID userId, Instant now);

    void add(String hash, UUID familyId, Instant now, Instant expiresAt);

    Optional<UUID> familyOf(String hash);

    /** Locks the family until the transaction ends, so rotations and revocations of one login run one at a time. */
    Optional<Family> lockFamily(UUID familyId);

    /** Read after the lock, so it sees what the holder before this one committed. */
    Optional<Token> token(String hash);

    void markUsed(String hash, Instant now);

    void revokeFamily(UUID familyId, Instant now);

    /** Deletes the families that hold no token still alive. Returns how many. */
    int deleteExpired(Instant now);
}
