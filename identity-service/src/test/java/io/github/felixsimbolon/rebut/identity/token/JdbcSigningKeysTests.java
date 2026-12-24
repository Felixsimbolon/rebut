package io.github.felixsimbolon.rebut.identity.token;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.identity.TestSettings;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Needs Docker: the partial unique index that keeps one active key. */
@Testcontainers(disabledWithoutDocker = true)
class JdbcSigningKeysTests {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");

    static JdbcClient jdbc;

    @BeforeAll
    static void migrate() {
        DataSource data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(data).load().migrate();
        jdbc = JdbcClient.create(data);
    }

    @BeforeEach
    void noKeys() {
        jdbc.sql("DELETE FROM signing_key").update();
    }

    private static StoredKey key(String kid) {
        return new StoredKey(kid, new SealedKey("private", "nonce", "data key", "data nonce", 1), "public",
                Instant.now(), null);
    }

    @Test
    void manyInstancesStartingAtOnceEndWithOneActiveKey() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> kids;
        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            kids = IntStream.range(0, 4).mapToObj(i -> pool.submit(() -> {
                KeyRing instance = new KeyRing(new JdbcSigningKeys(jdbc), new KeyCipher(TestSettings.defaults()),
                        TestSettings.defaults(), Clock.systemUTC());
                start.await();
                return instance.active().getKeyID();
            })).toList();
            start.countDown();
        }

        assertThat(kids).extracting(Future::get).containsOnly(kids.getFirst().get());
        assertThat(jdbc.sql("SELECT count(*) FROM signing_key").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void aSecondActiveKeyIsRefusedUntilTheFirstIsRetired() {
        JdbcSigningKeys store = new JdbcSigningKeys(jdbc);

        assertThat(store.insertActive(key("a"))).isTrue();
        assertThat(store.insertActive(key("b"))).isFalse();
        assertThat(store.retire("a", Instant.now())).isTrue();
        assertThat(store.retire("a", Instant.now())).isFalse();
        assertThat(store.insertActive(key("b"))).isTrue();

        assertThat(store.active()).map(StoredKey::kid).contains("b");
        assertThat(store.published(Instant.now().minusSeconds(60))).extracting(StoredKey::kid).containsExactlyInAnyOrder("a", "b");
        assertThat(store.published(Instant.now().plusSeconds(60))).extracting(StoredKey::kid).containsExactly("b");
        assertThat(store.deleteRetiredBefore(Instant.now().plusSeconds(60))).isEqualTo(1);
        assertThat(store.delete("b")).isTrue();
        assertThat(store.delete("b")).isFalse();
        assertThat(store.active()).isEmpty();
    }
}
