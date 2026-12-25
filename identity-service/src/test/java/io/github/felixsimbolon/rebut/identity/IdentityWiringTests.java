package io.github.felixsimbolon.rebut.identity;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.identity.account.AttemptLog;
import io.github.felixsimbolon.rebut.identity.token.KeyRing;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * The whole application context with no database: every bean finds what it needs, the attempt log and its transaction
 * template among them. Needs no Docker, unlike {@code IdentityContextTests}.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:1/identity_db",
        "spring.flyway.enabled=false",
        // 32 zero bytes: nothing is encrypted here.
        "identity.keys.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@DirtiesContext
class IdentityWiringTests {

    /** It would read the signing key from the database at startup. */
    @MockitoBean
    KeyRing keys;

    @Autowired
    AttemptLog attempts;

    @Test
    void theContextStartsAndTheAttemptsGoToTheDatabase() {
        assertThat(attempts.getClass().getSimpleName()).startsWith("JdbcAttemptLog");
    }
}
