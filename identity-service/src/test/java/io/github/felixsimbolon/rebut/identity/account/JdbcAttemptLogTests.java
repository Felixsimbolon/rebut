package io.github.felixsimbolon.rebut.identity.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Needs Docker: the attempt table on a real Postgres. */
@Testcontainers(disabledWithoutDocker = true)
class JdbcAttemptLogTests {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");

    static JdbcAttemptLog log;

    @BeforeAll
    static void migrate() {
        DataSource data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(data).load().migrate();
        log = new JdbcAttemptLog(JdbcClient.create(data), new TransactionTemplate(new DataSourceTransactionManager(data)));
    }

    @Test
    void attemptsAreReadByKeyOldestFirstAndForgotten() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        log.add("a", now);
        log.add("a", now.minusSeconds(60));
        log.add("b", now);

        assertThat(log.since("a", now.minusSeconds(60))).containsExactly(now.minusSeconds(60), now);
        assertThat(log.since("a", now.minusSeconds(30))).containsExactly(now);

        log.forgetBefore(now);
        assertThat(log.since("a", Instant.EPOCH)).containsExactly(now);
        log.clear("a");
        assertThat(log.since("a", Instant.EPOCH)).isEmpty();
        assertThat(log.since("b", Instant.EPOCH)).containsExactly(now);
    }

    /** Twenty callers at once, as two instances would be: exactly the limit passes. */
    @Test
    void parallelSignUpsFromOneAddressDoNotPassTheLimit() throws Exception {
        SignUpLimiter limiter = new SignUpLimiter(Clock.systemUTC(), 5, Duration.ofMinutes(10), log);
        List<Callable<Long>> calls = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            calls.add(() -> limiter.tryAcquire("192.0.2.44"));
        }

        int passed = 0;
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Future<Long> wait : pool.invokeAll(calls, 60, TimeUnit.SECONDS)) {
                passed += wait.get() == 0 ? 1 : 0;
            }
        }
        assertThat(passed).isEqualTo(5);
    }
}
