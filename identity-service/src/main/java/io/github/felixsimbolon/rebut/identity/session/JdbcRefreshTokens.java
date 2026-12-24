package io.github.felixsimbolon.rebut.identity.session;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcRefreshTokens implements RefreshTokenStore {

    private final JdbcClient jdbc;

    JdbcRefreshTokens(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void createFamily(UUID familyId, UUID userId, Instant now) {
        jdbc.sql("INSERT INTO refresh_family (id, user_id, created_at) VALUES (:id, :userId, :now)")
                .param("id", familyId).param("userId", userId).param("now", utc(now)).update();
    }

    @Override
    public void add(String hash, UUID familyId, Instant now, Instant expiresAt) {
        jdbc.sql("INSERT INTO refresh_token (token_hash, family_id, created_at, expires_at) "
                        + "VALUES (:hash, :family, :now, :expires)")
                .param("hash", hash).param("family", familyId).param("now", utc(now)).param("expires", utc(expiresAt))
                .update();
    }

    @Override
    public Optional<UUID> familyOf(String hash) {
        return jdbc.sql("SELECT family_id FROM refresh_token WHERE token_hash = :hash").param("hash", hash)
                .query(UUID.class).optional();
    }

    @Override
    public Optional<Family> lockFamily(UUID familyId) {
        return jdbc.sql("SELECT user_id, revoked_at IS NOT NULL AS revoked FROM refresh_family WHERE id = :id FOR UPDATE")
                .param("id", familyId)
                .query((rs, n) -> new Family(rs.getObject("user_id", UUID.class), rs.getBoolean("revoked")))
                .optional();
    }

    @Override
    public Optional<Token> token(String hash) {
        return jdbc.sql("SELECT expires_at, used_at IS NOT NULL AS used FROM refresh_token WHERE token_hash = :hash")
                .param("hash", hash)
                .query((rs, n) -> new Token(rs.getObject("expires_at", OffsetDateTime.class).toInstant(),
                        rs.getBoolean("used")))
                .optional();
    }

    @Override
    public void markUsed(String hash, Instant now) {
        jdbc.sql("UPDATE refresh_token SET used_at = :now WHERE token_hash = :hash")
                .param("now", utc(now)).param("hash", hash).update();
    }

    @Override
    public void revokeFamily(UUID familyId, Instant now) {
        jdbc.sql("UPDATE refresh_family SET revoked_at = :now WHERE id = :id AND revoked_at IS NULL")
                .param("now", utc(now)).param("id", familyId).update();
    }

    @Override
    public int deleteExpired(Instant now) {
        return jdbc.sql("DELETE FROM refresh_family f WHERE NOT EXISTS "
                        + "(SELECT 1 FROM refresh_token t WHERE t.family_id = f.id AND t.expires_at > :now)")
                .param("now", utc(now)).update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
