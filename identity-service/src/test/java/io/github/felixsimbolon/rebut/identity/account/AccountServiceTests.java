package io.github.felixsimbolon.rebut.identity.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

class AccountServiceTests {

    private final TestAccounts accounts = new TestAccounts();
    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final AccountService service = new AccountService(accounts, encoder, Clock.systemUTC());

    @Test
    void aSignUpKeepsAHashAndNeverThePassword() {
        Account made = service.signUp("Alice ", "correct horse", " alice@example.com ");

        assertThat(made.username()).isEqualTo("alice");
        assertThat(made.email()).isEqualTo("alice@example.com");
        assertThat(made.role()).isEqualTo(Account.USER);
        assertThat(made.passwordHash()).isNotEqualTo("correct horse").startsWith("$2");
        assertThat(encoder.matches("correct horse", made.passwordHash())).isTrue();
        assertThat(accounts.byUsername("alice")).contains(made);
    }

    @Test
    void theEmailIsOptional() {
        assertThat(service.signUp("bob.b", "long enough", null).email()).isNull();
        assertThat(service.signUp("carl_c", "long enough", "  ").email()).isNull();
    }

    @Test
    void aBadUsernameIsRefusedWithTheRule() {
        for (String bad : new String[] {null, "", "ab", "x".repeat(33), "has space", "semi;colon", "slash/er", "emojié"}) {
            assertThatThrownBy(() -> service.signUp(bad, "long enough", null))
                    .as("username %s", bad).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("3 to 32");
        }
        assertThat(accounts.byName).isEmpty();
    }

    @Test
    void aShortOrTooLongPasswordIsRefused() {
        assertThatThrownBy(() -> service.signUp("dave", "short12", null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least 8");
        assertThatThrownBy(() -> service.signUp("dave", null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.signUp("dave", "x".repeat(73), null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("72");
        assertThat(service.signUp("dave", "x".repeat(72), null)).isNotNull();
    }

    @Test
    void aBadEmailIsRefusedWithoutRepeatingIt() {
        assertThatThrownBy(() -> service.signUp("erin", "long enough", "not-an-email")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining("not-an-email");
    }

    @Test
    void aTakenNameIsRefusedEvenInAnotherCase() {
        service.signUp("frank", "long enough", null);

        assertThatThrownBy(() -> service.signUp("FRANK", "other password", null)).isInstanceOf(Accounts.UsernameTaken.class);
    }

    @Test
    void theAdminIsSeededOnceAndAnExistingNameIsLeftAlone() {
        assertThat(service.seedAdmin("admin", "local password")).isTrue();
        Account admin = accounts.byUsername("admin").orElseThrow();
        assertThat(admin.role()).isEqualTo(Account.ADMIN);

        assertThat(service.seedAdmin("admin", "another password")).isFalse();
        assertThat(accounts.byUsername("admin")).contains(admin);
    }

    @Test
    void theLogInCheckIsCaseInsensitiveAndAWrongPasswordOrNameGivesNothing() {
        Account made = service.signUp("gina", "long enough", null);

        assertThat(service.authenticate("GINA ", "long enough")).contains(made);
        assertThat(service.authenticate("gina", "not the one")).isEmpty();
        assertThat(service.authenticate("nobody", "long enough")).isEmpty();
    }

    @Test
    void aPasswordLongerThanBcryptReadsNeverMatchesInsteadOfFailing() {
        service.signUp("hans", "x".repeat(72), null);

        assertThat(service.authenticate("hans", "x".repeat(73))).isEmpty();
        assertThat(service.authenticate("nobody", "x".repeat(200))).isEmpty();
    }

    @Test
    void theSubjectNamesTheAccountIdAndNeverTheUsername() {
        Account made = service.signUp("ivan", "long enough", null);

        assertThat(made.subject()).isEqualTo("user-" + made.id()).doesNotContain("ivan");
    }
}
