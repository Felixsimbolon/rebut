package io.github.felixsimbolon.rebut.identity.token;

/**
 * A private key as the table keeps it: encrypted with its own data key, next to that data key encrypted with the
 * master key. Everything is base64.
 */
public record SealedKey(String ciphertext, String nonce, String dataKey, String dataKeyNonce, int masterKeyVersion) {
}
