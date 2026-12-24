package io.github.felixsimbolon.rebut.identity.session;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** The refresh tokens in maps. Locking is the database's part and is tested against Postgres. */
public class TestRefreshTokens implements RefreshTokenStore {

    private record Row(UUID family, Instant expiresAt, boolean used) {
    }

    final Map<String, Row> tokens = new HashMap<>();
    private final Map<UUID, Family> families = new HashMap<>();

    @Override
    public void createFamily(UUID familyId, UUID userId, Instant now) {
        families.put(familyId, new Family(userId, false));
    }

    @Override
    public void add(String hash, UUID familyId, Instant now, Instant expiresAt) {
        tokens.put(hash, new Row(familyId, expiresAt, false));
    }

    @Override
    public Optional<UUID> familyOf(String hash) {
        return Optional.ofNullable(tokens.get(hash)).map(Row::family);
    }

    @Override
    public Optional<Family> lockFamily(UUID familyId) {
        return Optional.ofNullable(families.get(familyId));
    }

    @Override
    public Optional<Token> token(String hash) {
        return Optional.ofNullable(tokens.get(hash)).map(r -> new Token(r.expiresAt(), r.used()));
    }

    @Override
    public void markUsed(String hash, Instant now) {
        tokens.computeIfPresent(hash, (h, r) -> new Row(r.family(), r.expiresAt(), true));
    }

    @Override
    public void revokeFamily(UUID familyId, Instant now) {
        families.computeIfPresent(familyId, (id, f) -> new Family(f.userId(), true));
    }

    @Override
    public int deleteExpired(Instant now) {
        int before = families.size();
        families.keySet().removeIf(f -> tokens.values().stream().noneMatch(t -> t.family().equals(f) && t.expiresAt().isAfter(now)));
        return before - families.size();
    }
}
