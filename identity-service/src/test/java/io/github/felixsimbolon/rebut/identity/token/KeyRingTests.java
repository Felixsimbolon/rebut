package io.github.felixsimbolon.rebut.identity.token;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.jwk.RSAKey;
import io.github.felixsimbolon.rebut.identity.MovingClock;
import io.github.felixsimbolon.rebut.identity.TestSettings;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class KeyRingTests {

    private final MovingClock clock = new MovingClock();
    private final TestSigningKeys store = new TestSigningKeys();
    private final KeyRing keys = new KeyRing(store, TestSettings.defaults(), clock);

    @Test
    void theFirstUseCreatesOneKeyAndLaterUsesKeepIt() {
        String first = keys.active().getKeyID();

        assertThat(keys.active().getKeyID()).isEqualTo(first);
        assertThat(store.size()).isEqualTo(1);
        assertThat(keys.published()).extracting(RSAKey::getKeyID).containsExactly(first);
        assertThat(keys.published().getFirst().isPrivate()).isFalse();
    }

    @Test
    void afterARotationTheNewKeySignsAndTheOldOneStaysPublishedUntilItsTokensExpired() {
        String old = keys.active().getKeyID();

        String fresh = keys.rotate();

        assertThat(fresh).isNotEqualTo(old).isEqualTo(keys.active().getKeyID());
        assertThat(keys.published()).extracting(RSAKey::getKeyID).containsExactlyInAnyOrder(fresh, old);

        // Access lifetime 15 minutes plus a margin of 5.
        clock.advance(Duration.ofMinutes(19));
        assertThat(keys.published()).extracting(RSAKey::getKeyID).contains(old);
        clock.advance(Duration.ofMinutes(2));
        assertThat(keys.published()).extracting(RSAKey::getKeyID).containsExactly(fresh);
        assertThat(keys.deleteExpired()).isEqualTo(1);
        assertThat(store.size()).isEqualTo(1);
    }

    @Test
    void theScheduledCheckRotatesOnlyAKeyOlderThanTheInterval() {
        String first = keys.active().getKeyID();
        clock.advance(Duration.ofDays(29));
        assertThat(keys.rotateIfDue()).isFalse();
        assertThat(keys.active().getKeyID()).isEqualTo(first);

        clock.advance(Duration.ofDays(2));
        assertThat(keys.rotateIfDue()).isTrue();
        assertThat(keys.active().getKeyID()).isNotEqualTo(first);
        assertThat(keys.rotateIfDue()).isFalse();
    }
}
