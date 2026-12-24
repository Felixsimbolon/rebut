package io.github.felixsimbolon.rebut.identity.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Needs Docker: runs the real migration on a real Postgres, as CI does. */
@Testcontainers(disabledWithoutDocker = true)
class JdbcAccountsTests {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");

    static JdbcAccounts accounts;

    @BeforeAll
    static void migrate() {
        DataSource data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(data).load().migrate();
        accounts = new JdbcAccounts(JdbcClient.create(data));
    }

    private static Account account(String username, String role) {
        return new Account(UUID.randomUUID(), username, "$2a$10$hash", null, role, Instant.now().truncatedTo(ChronoUnit.MICROS));
    }

    @Test
    void anAddedAccountIsReadBackByNameAndById() {
        Account added = accounts.add(new Account(UUID.randomUUID(), "read.back", "$2a$10$hash", "me@example.com", Account.USER,
                Instant.now().truncatedTo(ChronoUnit.MICROS)));

        assertThat(accounts.byUsername("read.back")).contains(added);
        assertThat(accounts.byId(added.id())).contains(added);
        assertThat(accounts.byUsername("nobody.here")).isEmpty();
    }

    @Test
    void theUniqueIndexRefusesASecondAccountOfTheSameName() {
        accounts.add(account("only.one", Account.USER));

        assertThatThrownBy(() -> accounts.add(account("only.one", Account.USER))).isInstanceOf(Accounts.UsernameTaken.class);
    }

    @Test
    void theRoleIsKeptAndAnUnknownRoleIsRefusedByTheTable() {
        accounts.add(account("the.admin", Account.ADMIN));

        assertThat(accounts.byUsername("the.admin").orElseThrow().role()).isEqualTo(Account.ADMIN);
        assertThatThrownBy(() -> accounts.add(account("odd.role", "ROOT"))).isInstanceOf(Exception.class);
    }
}
