package io.github.felixsimbolon.rebut.identity.account;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcAccounts implements Accounts {

    private static final String COLUMNS = "id, username, password_hash, email, role, created_at";

    private final JdbcClient jdbc;

    public JdbcAccounts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Account> byUsername(String username) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM users WHERE username = :username")
                .param("username", username).query(this::row).optional();
    }

    @Override
    public Optional<Account> byId(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM users WHERE id = :id").param("id", id).query(this::row).optional();
    }

    /** The unique index decides a race between two sign ups for one name; a prior read could not. */
    @Override
    public Account add(Account account) {
        try {
            jdbc.sql("INSERT INTO users (" + COLUMNS + ") VALUES (:id, :username, :hash, :email, :role, :createdAt)")
                    .param("id", account.id())
                    .param("username", account.username())
                    .param("hash", account.passwordHash())
                    .param("email", account.email())
                    .param("role", account.role())
                    .param("createdAt", OffsetDateTime.ofInstant(account.createdAt(), ZoneOffset.UTC))
                    .update();
        } catch (DuplicateKeyException e) {
            throw new UsernameTaken(account.username());
        }
        return account;
    }

    private Account row(ResultSet rs, int n) throws SQLException {
        return new Account(rs.getObject("id", UUID.class), rs.getString("username"), rs.getString("password_hash"),
                rs.getString("email"), rs.getString("role"), rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
