package io.github.felixsimbolon.rebut.identity.token;

import io.github.felixsimbolon.rebut.identity.IdentityProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Envelope encryption of the private signing keys with AES-GCM. Each key gets a data key of its own, and only the data
 * key is encrypted with the master key from the environment. The table holds nothing but encrypted material, so a copy
 * of the database alone cannot sign tokens.
 */
@Component
public class KeyCipher {

    /** Stored with each row, so a later change of master key can tell which rows need the old one. */
    static final int MASTER_KEY_VERSION = 1;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKey master;
    private final SecureRandom random = new SecureRandom();

    public KeyCipher(IdentityProperties properties) {
        this.master = masterKey(properties.keys().encryptionKey());
    }

    /** The kid is authenticated along with the key, so one row's ciphertext cannot be moved under another kid. */
    SealedKey seal(byte[] privateKey, String kid) {
        byte[] dataKey = randomBytes(KEY_BYTES);
        byte[] nonce = randomBytes(NONCE_BYTES);
        byte[] dataKeyNonce = randomBytes(NONCE_BYTES);
        try {
            byte[] ciphertext = gcm(Cipher.ENCRYPT_MODE, new SecretKeySpec(dataKey, "AES"), nonce, kid, privateKey);
            byte[] wrapped = gcm(Cipher.ENCRYPT_MODE, master, dataKeyNonce, kid, dataKey);
            Base64.Encoder base64 = Base64.getEncoder();
            return new SealedKey(base64.encodeToString(ciphertext), base64.encodeToString(nonce),
                    base64.encodeToString(wrapped), base64.encodeToString(dataKeyNonce), MASTER_KEY_VERSION);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not encrypt a signing key", e);
        }
    }

    byte[] open(SealedKey sealed, String kid) {
        String problem = "The signing key " + kid + " cannot be decrypted: IDENTITY_KEY_ENCRYPTION_KEY is not the key "
                + "it was stored with, or the row was changed. Restore that key, or delete the row and restart.";
        if (sealed.masterKeyVersion() != MASTER_KEY_VERSION) {
            throw new IllegalStateException(problem);
        }
        try {
            Base64.Decoder base64 = Base64.getDecoder();
            byte[] dataKey = gcm(Cipher.DECRYPT_MODE, master, base64.decode(sealed.dataKeyNonce()), kid,
                    base64.decode(sealed.dataKey()));
            return gcm(Cipher.DECRYPT_MODE, new SecretKeySpec(dataKey, "AES"), base64.decode(sealed.nonce()), kid,
                    base64.decode(sealed.ciphertext()));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException(problem, e);
        }
    }

    private static byte[] gcm(int mode, SecretKey key, byte[] nonce, String kid, byte[] input)
            throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD(kid.getBytes(StandardCharsets.UTF_8));
        return cipher.doFinal(input);
    }

    private byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        return bytes;
    }

    /** No default and no start without it: keys written under a guessable stand-in would look protected. */
    private static SecretKey masterKey(String configured) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(configured.strip());
        } catch (IllegalArgumentException e) {
            bytes = new byte[0];
        }
        if (bytes.length != KEY_BYTES) {
            throw new IllegalStateException("IDENTITY_KEY_ENCRYPTION_KEY (identity.keys.encryption-key) must be "
                    + KEY_BYTES + " bytes in base64, for example from: openssl rand -base64 32");
        }
        return new SecretKeySpec(bytes, "AES");
    }
}
