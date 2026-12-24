package io.github.felixsimbolon.rebut.identity.token;

import java.time.Instant;

/** One row of signing_key. Keys are base64 DER: PKCS8 for the private one, X.509 for the public one. */
public record StoredKey(String kid, String privateKey, String publicKey, Instant createdAt, Instant retiredAt) {

    public boolean active() {
        return retiredAt == null;
    }

    @Override
    public String toString() {
        // The record default would print the private key.
        return "StoredKey[kid=" + kid + ", createdAt=" + createdAt + ", retiredAt=" + retiredAt + "]";
    }
}
