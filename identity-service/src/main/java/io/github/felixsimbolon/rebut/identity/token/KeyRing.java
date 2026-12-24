package io.github.felixsimbolon.rebut.identity.token;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import io.github.felixsimbolon.rebut.identity.IdentityProperties;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The signing keys. The table says which key is active, so every instance signs with the same one and a rotation
 * on one is seen by all at their next token.
 */
@Service
public class KeyRing {

    private static final Logger log = LoggerFactory.getLogger(KeyRing.class);
    private static final int KEY_BITS = 2048;

    private final SigningKeyStore store;
    private final KeyCipher cipher;
    private final IdentityProperties properties;
    private final Clock clock;
    /** Parsed keys by kid; a kid never changes its key. Publishing a key needs no decryption, so two maps. */
    private final Map<String, RSAKey> signing = new ConcurrentHashMap<>();
    private final Map<String, RSAKey> verifying = new ConcurrentHashMap<>();

    public KeyRing(SigningKeyStore store, KeyCipher cipher, IdentityProperties properties, Clock clock) {
        this.store = store;
        this.cipher = cipher;
        this.properties = properties;
        this.clock = clock;
    }

    /** The key that signs, private part included. Creates the first one. */
    public RSAKey active() {
        Optional<StoredKey> stored = store.active();
        if (stored.isEmpty()) {
            if (store.insertActive(generate())) {
                log.info("Created the first signing key.");
            }
            stored = store.active();
        }
        StoredKey key = stored.orElseThrow(() -> new IllegalStateException("No active signing key"));
        return signing.computeIfAbsent(key.kid(), kid -> withPrivate(key));
    }

    /** The public halves a verifier may meet: the active key and those retired too recently to drop. */
    public List<RSAKey> published() {
        return store.published(Instant.now(clock).minus(properties.keyRetention())).stream()
                .map(key -> verifying.computeIfAbsent(key.kid(), kid -> publicOnly(key).build()))
                .toList();
    }

    /** Retires the active key and makes a new one. Returns the kid that signs from now on. */
    @Transactional
    public String rotate() {
        return replace(active().getKeyID());
    }

    /** Rotates only when the active key is older than the rotation interval. */
    @Transactional
    public boolean rotateIfDue() {
        Optional<StoredKey> stored = store.active();
        Instant due = Instant.now(clock).minus(properties.keys().rotationInterval());
        if (stored.isEmpty() || stored.get().createdAt().isAfter(due)) {
            return false;
        }
        replace(stored.get().kid());
        return true;
    }

    /**
     * For a key that has leaked. The row is deleted, so the key is no longer published and its private half is gone,
     * and if it was the signing one another takes over in the same transaction. False when there is no such key.
     */
    @Transactional
    public boolean revoke(String kid) {
        if (!store.delete(kid)) {
            return false;
        }
        signing.remove(kid);
        verifying.remove(kid);
        if (store.active().isEmpty()) {
            store.insertActive(generate());
        }
        log.warn("Revoked the signing key {}. Tokens signed with it are no longer accepted here.", kid);
        return true;
    }

    public int deleteExpired() {
        return store.deleteRetiredBefore(Instant.now(clock).minus(properties.keyRetention()));
    }

    /** By kid, so two instances rotating the same old key at once end with one new key, not two rotations. */
    private String replace(String oldKid) {
        if (store.retire(oldKid, Instant.now(clock)) && store.insertActive(generate())) {
            String kid = store.active().orElseThrow().kid();
            log.info("Rotated the signing key from {} to {}.", oldKid, kid);
            return kid;
        }
        return active().getKeyID();
    }

    private StoredKey generate() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(KEY_BITS);
            KeyPair pair = generator.generateKeyPair();
            String kid = new RSAKey.Builder((RSAPublicKey) pair.getPublic()).keyIDFromThumbprint().build().getKeyID();
            Base64.Encoder base64 = Base64.getEncoder();
            return new StoredKey(kid, cipher.seal(pair.getPrivate().getEncoded(), kid),
                    base64.encodeToString(pair.getPublic().getEncoded()), Instant.now(clock), null);
        } catch (GeneralSecurityException | JOSEException e) {
            throw new IllegalStateException("Could not generate a signing key", e);
        }
    }

    private RSAKey withPrivate(StoredKey key) {
        byte[] pkcs8 = cipher.open(key.privateKey(), key.kid());
        try {
            RSAPrivateKey privateKey = (RSAPrivateKey) KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
            return publicOnly(key).privateKey(privateKey).build();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("The signing key " + key.kid() + " cannot be read", e);
        }
    }

    private static RSAKey.Builder publicOnly(StoredKey key) {
        try {
            RSAPublicKey publicKey = (RSAPublicKey) KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(key.publicKey())));
            return new RSAKey.Builder(publicKey).keyID(key.kid()).keyUse(KeyUse.SIGNATURE).algorithm(JWSAlgorithm.RS256);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("The signing key " + key.kid() + " cannot be read", e);
        }
    }
}
