package io.github.felixsimbolon.rebut.identity.session;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.identity.account.Account;
import io.github.felixsimbolon.rebut.identity.account.JdbcAccounts;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Needs Docker: the locking that unit tests cannot show. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class JdbcRefreshTokensTests {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");

    @Autowired
    RefreshTokens tokens;
    @Autowired
    JdbcAccounts accounts;

    private UUID user() {
        return accounts.add(new Account(UUID.randomUUID(), "u" + UUID.randomUUID().toString().substring(0, 8),
                "$2a$10$hash", null, Account.USER, Instant.now().truncatedTo(ChronoUnit.MICROS))).id();
    }

    @Test
    void theSameTokenUsedByTwoCallersAtOnceRotatesOnceAndRevokesTheFamily() throws Exception {
        for (int round = 0; round < 10; round++) {
            String first = tokens.start(user());
            CountDownLatch start = new CountDownLatch(1);
            List<Optional<RefreshTokens.Rotated>> results;
            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                List<Future<Optional<RefreshTokens.Rotated>>> futures = java.util.stream.IntStream.range(0, 2)
                        .mapToObj(i -> pool.submit(() -> {
                            start.await();
                            return tokens.rotate(first);
                        })).toList();
                start.countDown();
                results = List.of(futures.get(0).get(), futures.get(1).get());
            }

            assertThat(results).filteredOn(Optional::isPresent).hasSize(1);
            String successor = results.stream().flatMap(Optional::stream).findFirst().orElseThrow().token();
            assertThat(tokens.rotate(successor)).as("the second use revoked the family").isEmpty();
        }
    }
}
