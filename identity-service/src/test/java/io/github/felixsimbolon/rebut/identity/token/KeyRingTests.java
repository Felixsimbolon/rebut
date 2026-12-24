package io.github.felixsimbolon.rebut.identity.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.jwk.RSAKey;
import io.github.felixsimbolon.rebut.identity.IdentityProperties;
import io.github.felixsimbolon.rebut.identity.MovingClock;
import io.github.felixsimbolon.rebut.identity.TestSettings;
import java.security.KeyFactory;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class KeyRingTests {

    private final MovingClock clock = new MovingClock();
    private final TestSigningKeys store = new TestSigningKeys();
    private final KeyRing keys = keyRing(TestSettings.defaults());

    private KeyRing keyRing(IdentityProperties settings) {
        return new KeyRing(store, new KeyCipher(settings), settings, clock);
    }

    @Test
    void theFirstUseCreatesOneKeyAndLaterUsesKeepIt() {
        String first = keys.active().getKeyID();

        assertThat(keys.active().getKeyID()).isEqualTo(first);
        assertThat(store.size()).isEqualTo(1);
        assertThat(keys.published()).extracting(RSAKey::getKeyID).containsExactly(first);
        assertThat(keys.published().getFirst().isPrivate()).isFalse();
    }

    @Test
    void thePrivateKeyIsStoredEncryptedAndAnotherInstanceWithTheSameMasterKeyCanSignWithIt() throws Exception {
        RSAKey first = keys.active();

        SealedKey stored = store.active().orElseThrow().privateKey();
        assertThat(stored.ciphertext())
                .doesNotContain(Base64.getEncoder().encodeToString(first.toPrivateKey().getEncoded()));
        assertThatThrownBy(() -> KeyFactory.getInstance("RSA")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(stored.ciphertext()))))
                .isInstanceOf(InvalidKeySpecException.class);
        assertThat(keyRing(TestSettings.defaults()).active().toPrivateKey()).isEqualTo(first.toPrivateKey());
    }

    @Test
    void withAnotherMasterKeyNothingCanBeSignedButThePublicKeyIsStillPublished() {
        String kid = keys.active().getKeyID();
        KeyRing misconfigured = keyRing(TestSettings.withMasterKey(Base64.getEncoder().encodeToString(new byte[32])));

        assertThatThrownBy(misconfigured::active).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("IDENTITY_KEY_ENCRYPTION_KEY");
        assertThat(misconfigured.published()).extracting(RSAKey::getKeyID).containsExactly(kid);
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
    void aRevokedKeyIsGoneAtOnceAndAnotherOneSignsIfItWasTheActiveOne() {
        String leaked = keys.active().getKeyID();

        assertThat(keys.revoke(leaked)).isTrue();

        String fresh = keys.active().getKeyID();
        assertThat(fresh).isNotEqualTo(leaked);
        assertThat(keys.published()).extracting(RSAKey::getKeyID).containsExactly(fresh);
        assertThat(keys.revoke(leaked)).isFalse();
    }

    @Test
    void revokingARetiredKeyLeavesTheActiveOneAlone() {
        String old = keys.active().getKeyID();
        String current = keys.rotate();

        assertThat(keys.revoke(old)).isTrue();

        assertThat(keys.active().getKeyID()).isEqualTo(current);
        assertThat(keys.published()).extracting(RSAKey::getKeyID).containsExactly(current);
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
