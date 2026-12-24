package io.github.felixsimbolon.rebut.identity.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.felixsimbolon.rebut.identity.TestSettings;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class KeyCipherTests {

    private static final byte[] PRIVATE_KEY = "the private key bytes".getBytes();

    private final KeyCipher cipher = new KeyCipher(TestSettings.defaults());

    @Test
    void whatIsSealedOpensToTheSameBytesAndNeverLooksTheSameTwice() {
        SealedKey first = cipher.seal(PRIVATE_KEY, "kid-1");
        SealedKey second = cipher.seal(PRIVATE_KEY, "kid-1");

        assertThat(cipher.open(first, "kid-1")).isEqualTo(PRIVATE_KEY);
        assertThat(second.ciphertext()).isNotEqualTo(first.ciphertext());
        assertThat(second.dataKey()).isNotEqualTo(first.dataKey());
        assertThat(second.nonce()).isNotEqualTo(first.nonce());
        assertThat(first.masterKeyVersion()).isEqualTo(1);
    }

    @Test
    void aChangedRowOrAnotherKidOrAnotherVersionDoesNotOpen() {
        SealedKey sealed = cipher.seal(PRIVATE_KEY, "kid-1");
        byte[] changed = Base64.getDecoder().decode(sealed.ciphertext());
        changed[0] ^= 1;
        SealedKey tampered = new SealedKey(Base64.getEncoder().encodeToString(changed), sealed.nonce(), sealed.dataKey(),
                sealed.dataKeyNonce(), sealed.masterKeyVersion());
        SealedKey newer = new SealedKey(sealed.ciphertext(), sealed.nonce(), sealed.dataKey(), sealed.dataKeyNonce(), 2);

        assertThatThrownBy(() -> cipher.open(tampered, "kid-1")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.open(sealed, "kid-2")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.open(newer, "kid-1")).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not base64 !", "c2hvcnQ="})
    void theServiceDoesNotStartWithoutAUsableMasterKey(String masterKey) {
        assertThatThrownBy(() -> new KeyCipher(TestSettings.withMasterKey(masterKey)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("IDENTITY_KEY_ENCRYPTION_KEY");
    }
}
