package io.github.felixsimbolon.rebut.identity.session;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.identity.MovingClock;
import io.github.felixsimbolon.rebut.identity.TestSettings;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RefreshTokensTests {

    private final MovingClock clock = new MovingClock();
    private final TestRefreshTokens store = new TestRefreshTokens();
    private final RefreshTokens tokens = new RefreshTokens(store, TestSettings.defaults(), clock);
    private final UUID user = UUID.randomUUID();

    @Test
    void aTokenIsThirtyTwoRandomBytesAndOnlyItsHashIsStored() {
        String token = tokens.start(user);

        assertThat(Base64.getUrlDecoder().decode(token)).hasSize(32);
        assertThat(store.tokens).containsOnlyKeys(RefreshTokens.hash(token)).doesNotContainKey(token);
    }

    @Test
    void everyUseGivesANewTokenForTheSameUser() {
        String first = tokens.start(user);

        RefreshTokens.Rotated second = tokens.rotate(first).orElseThrow();
        RefreshTokens.Rotated third = tokens.rotate(second.token()).orElseThrow();

        assertThat(second.userId()).isEqualTo(user);
        assertThat(third.token()).isNotIn(first, second.token());
    }

    @Test
    void aUsedTokenPresentedAgainRevokesTheWholeFamily() {
        String first = tokens.start(user);
        String second = tokens.rotate(first).orElseThrow().token();
        String elsewhere = tokens.start(user);

        assertThat(tokens.rotate(first)).isEmpty();

        assertThat(tokens.rotate(second)).as("the newest token of the revoked family").isEmpty();
        assertThat(tokens.rotate(elsewhere)).as("another login of the same user").isPresent();
    }

    @Test
    void logOutRevokesTheFamilyAlsoWithAnOlderToken() {
        String first = tokens.start(user);
        String second = tokens.rotate(first).orElseThrow().token();

        tokens.revoke(first);

        assertThat(tokens.rotate(second)).isEmpty();
    }

    @Test
    void anExpiredAnUnknownAndAMissingTokenGiveNothing() {
        String token = tokens.start(user);
        clock.advance(Duration.ofDays(7));

        assertThat(tokens.rotate(token)).isEmpty();
        assertThat(tokens.rotate("never issued")).isEmpty();
        assertThat(tokens.rotate(null)).isEmpty();
        tokens.revoke("never issued");
        tokens.revoke(null);
        assertThat(tokens.deleteExpired()).isEqualTo(1);
    }
}
