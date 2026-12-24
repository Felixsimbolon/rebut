package io.github.felixsimbolon.rebut.gateway.auth;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import io.github.felixsimbolon.rebut.gateway.GatewayProperties;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.text.ParseException;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

/**
 * The public keys tokens are checked against. Identity's are fetched on first use and cached, so a request costs no
 * call to identity and identity can be down for as long as the cached keys are the ones in use.
 */
@Component
class IssuerKeys {

    /** The key is not known and identity could not be asked, so the token can be neither accepted nor refused. */
    static final class Unavailable extends Exception {
        private Unavailable() {
            super("The signing keys could not be read");
        }
    }

    private static final Logger log = LoggerFactory.getLogger(IssuerKeys.class);

    private final Map<String, RSAPublicKey> extra;
    private final URI jwksUri;
    private final AuthProperties properties;
    private final HttpClient client;
    private final ReentrantLock refreshing = new ReentrantLock();
    private volatile Map<String, RSAPublicKey> fetched = Map.of();
    private volatile long fetchedAt;
    private long attemptedAt;
    private boolean attempted;
    private boolean failed;

    IssuerKeys(AuthProperties properties, GatewayProperties gateway) {
        this.properties = properties;
        this.jwksUri = URI.create(properties.jwksUrl() == null || properties.jwksUrl().isBlank()
                ? gateway.identityUrl() + "/.well-known/jwks.json"
                : properties.jwksUrl());
        this.client = HttpClient.newBuilder().connectTimeout(properties.jwksTimeout()).build();
        Map<String, RSAPublicKey> configured = new HashMap<>();
        properties.extraPublicKeys().forEach(location -> configured.putAll(read(location)));
        this.extra = Map.copyOf(configured);
        if (!extra.isEmpty()) {
            log.warn("Tokens signed by {} extra key(s) are trusted: {}", extra.size(), properties.extraPublicKeys());
        }
    }

    /** Null when no trusted key has this id. */
    RSAPublicKey find(String keyId) throws Unavailable {
        RSAPublicKey key = extra.get(keyId);
        if (key != null) {
            return key;
        }
        key = fetched.get(keyId);
        if (key != null) {
            refreshIfOld();
            return fetched.get(keyId);
        }
        refreshing.lock();
        try {
            // Another request may have fetched it while this one waited.
            if (!fetched.containsKey(keyId) && mayFetch()) {
                fetch();
            }
            key = fetched.get(keyId);
            if (key == null && failed) {
                throw new Unavailable();
            }
            return key;
        } finally {
            refreshing.unlock();
        }
    }

    /**
     * Fetches now, whatever the interval says: for the moment after a key was revoked at identity, while the cache
     * still trusts it. If identity cannot be asked the keys held stay, a revoked one included.
     */
    Set<String> reload() throws Unavailable {
        refreshing.lock();
        try {
            fetch();
            if (failed) {
                throw new Unavailable();
            }
            return fetched.keySet();
        } finally {
            refreshing.unlock();
        }
    }

    /** One request refreshes; the others go on with the keys they have. */
    private void refreshIfOld() {
        if (System.nanoTime() - fetchedAt < properties.jwksMaxAge().toNanos() || !refreshing.tryLock()) {
            return;
        }
        try {
            if (mayFetch()) {
                fetch();
            }
        } finally {
            refreshing.unlock();
        }
    }

    private boolean mayFetch() {
        return !attempted || System.nanoTime() - attemptedAt >= properties.jwksMinRefetchInterval().toNanos();
    }

    private void fetch() {
        attempted = true;
        attemptedAt = System.nanoTime();
        failed = true;
        HttpRequest request = HttpRequest.newBuilder(jwksUri).timeout(properties.jwksTimeout()).GET().build();
        try {
            HttpResponse<String> response = client.send(request, BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("Reading the signing keys from {} answered {}", jwksUri, response.statusCode());
                return;
            }
            fetched = rsaKeys(JWKSet.parse(response.body()));
            fetchedAt = System.nanoTime();
            failed = false;
        } catch (IOException | ParseException | JOSEException e) {
            log.warn("The signing keys could not be read from {}: {}", jwksUri, e.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static Map<String, RSAPublicKey> rsaKeys(JWKSet set) throws JOSEException {
        Map<String, RSAPublicKey> keys = new HashMap<>();
        for (JWK jwk : set.getKeys()) {
            if (jwk instanceof RSAKey rsa && rsa.getKeyID() != null) {
                keys.put(rsa.getKeyID(), rsa.toRSAPublicKey());
            }
        }
        return Map.copyOf(keys);
    }

    /** A wrong location stops the start: a test setup that silently trusted nothing would be hard to diagnose. */
    private static Map<String, RSAPublicKey> read(String location) {
        Resource resource = location.startsWith("classpath:")
                ? new ClassPathResource(location.substring("classpath:".length()))
                : new FileSystemResource(location.startsWith("file:") ? location.substring("file:".length()) : location);
        try (InputStream in = resource.getInputStream()) {
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return content.contains("-----BEGIN") ? pemKey(content) : rsaKeys(JWKSet.parse(content));
        } catch (IOException | ParseException | JOSEException | GeneralSecurityException e) {
            throw new IllegalStateException("The public key file " + location + " could not be read", e);
        }
    }

    /** A PEM file carries no key id, so the key is known by its RFC 7638 thumbprint. */
    private static Map<String, RSAPublicKey> pemKey(String pem) throws GeneralSecurityException, JOSEException {
        String base64 = pem.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
        RSAPublicKey key = (RSAPublicKey) KeyFactory.getInstance("RSA")
                .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
        return Map.of(new RSAKey.Builder(key).build().computeThumbprint().toString(), key);
    }
}
