package io.github.felixsimbolon.rebut.identity.session;

import io.github.felixsimbolon.rebut.identity.IdentityProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Opaque refresh tokens, used once each. A login starts a family; every rotation adds to it. A token that comes back
 * a second time was copied by someone, and which of the two holders is the thief cannot be told, so the whole family
 * is revoked and both have to log in again.
 */
@Service
public class RefreshTokens {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokens.class);
    private static final int TOKEN_BYTES = 32;

    public record Rotated(UUID userId, String token) {
    }

    private final RefreshTokenStore store;
    private final IdentityProperties properties;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public RefreshTokens(RefreshTokenStore store, IdentityProperties properties, Clock clock) {
        this.store = store;
        this.properties = properties;
        this.clock = clock;
    }

    /** A new family for a fresh login or sign up. */
    @Transactional
    public String start(UUID userId) {
        UUID family = UUID.randomUUID();
        Instant now = Instant.now(clock);
        store.createFamily(family, userId, now);
        return issue(family, now);
    }

    /**
     * Uses the token up and gives its successor, or nothing when it is unknown, expired, revoked or already used.
     * Nothing is thrown, because a throw would roll back the revocation of the family.
     */
    @Transactional
    public Optional<Rotated> rotate(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String hash = hash(token);
        Optional<UUID> familyId = store.familyOf(hash);
        if (familyId.isEmpty()) {
            return Optional.empty();
        }
        Optional<RefreshTokenStore.Family> family = store.lockFamily(familyId.get());
        if (family.isEmpty() || family.get().revoked()) {
            return Optional.empty();
        }
        Instant now = Instant.now(clock);
        Optional<RefreshTokenStore.Token> known = store.token(hash);
        if (known.isEmpty()) {
            return Optional.empty();
        }
        if (known.get().used()) {
            store.revokeFamily(familyId.get(), now);
            log.warn("A used refresh token was presented again; family {} of user {} is revoked.", familyId.get(),
                    family.get().userId());
            return Optional.empty();
        }
        if (!now.isBefore(known.get().expiresAt())) {
            return Optional.empty();
        }
        store.markUsed(hash, now);
        return Optional.of(new Rotated(family.get().userId(), issue(familyId.get(), now)));
    }

    /** Log out: revokes the family of any of its tokens. An unknown token changes nothing. */
    @Transactional
    public void revoke(String token) {
        if (token == null || token.isBlank()) {
            return;
        }
        store.familyOf(hash(token)).ifPresent(family -> {
            if (store.lockFamily(family).isPresent()) {
                store.revokeFamily(family, Instant.now(clock));
            }
        });
    }

    @Transactional
    public int deleteExpired() {
        return store.deleteExpired(Instant.now(clock));
    }

    private String issue(UUID family, Instant now) {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        store.add(hash(token), family, now, now.plus(properties.refreshTokenLifetime()));
        return token;
    }

    static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
