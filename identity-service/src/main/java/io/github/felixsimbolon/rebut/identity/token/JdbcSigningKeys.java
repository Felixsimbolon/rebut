package io.github.felixsimbolon.rebut.identity.token;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcSigningKeys implements SigningKeyStore {

    private static final String COLUMNS = "kid, private_key, public_key, created_at, retired_at";

    private final JdbcClient jdbc;

    JdbcSigningKeys(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<StoredKey> active() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM signing_key WHERE retired_at IS NULL").query(JdbcSigningKeys::row)
                .optional();
    }

    @Override
    public List<StoredKey> published(Instant retiredAfter) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM signing_key WHERE retired_at IS NULL OR retired_at > :after "
                        + "ORDER BY created_at DESC")
                .param("after", utc(retiredAfter)).query(JdbcSigningKeys::row).list();
    }

    @Override
    public boolean insertActive(StoredKey key) {
        // The partial unique index refuses a second active key; a concurrent insert waits for the first one's commit.
        return jdbc.sql("INSERT INTO signing_key (kid, private_key, public_key, created_at) "
                        + "VALUES (:kid, :privateKey, :publicKey, :createdAt) ON CONFLICT DO NOTHING")
                .param("kid", key.kid())
                .param("privateKey", key.privateKey())
                .param("publicKey", key.publicKey())
                .param("createdAt", utc(key.createdAt()))
                .update() == 1;
    }

    @Override
    public boolean retire(String kid, Instant at) {
        return jdbc.sql("UPDATE signing_key SET retired_at = :at WHERE kid = :kid AND retired_at IS NULL")
                .param("at", utc(at)).param("kid", kid).update() == 1;
    }

    @Override
    public int deleteRetiredBefore(Instant cutoff) {
        return jdbc.sql("DELETE FROM signing_key WHERE retired_at < :cutoff").param("cutoff", utc(cutoff)).update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static StoredKey row(ResultSet rs, int n) throws SQLException {
        OffsetDateTime retired = rs.getObject("retired_at", OffsetDateTime.class);
        return new StoredKey(rs.getString("kid"), rs.getString("private_key"), rs.getString("public_key"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(), retired == null ? null : retired.toInstant());
    }
}
