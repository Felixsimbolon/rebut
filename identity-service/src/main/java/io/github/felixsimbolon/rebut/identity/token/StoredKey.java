package io.github.felixsimbolon.rebut.identity.token;

import java.time.Instant;

/** One row of signing_key. The public key is base64 X.509; the private one is PKCS8, encrypted. */
public record StoredKey(String kid, SealedKey privateKey, String publicKey, Instant createdAt, Instant retiredAt) {

    public boolean active() {
        return retiredAt == null;
    }

    @Override
    public String toString() {
        // Without the key material, encrypted or not: nothing of it belongs in a log.
        return "StoredKey[kid=" + kid + ", createdAt=" + createdAt + ", retiredAt=" + retiredAt + "]";
    }
}
