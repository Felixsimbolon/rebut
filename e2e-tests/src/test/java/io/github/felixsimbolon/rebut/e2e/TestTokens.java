package io.github.felixsimbolon.rebut.e2e;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Signs tokens the way identity does, with the test-only key that docker-compose.e2e.yml makes the gateway trust,
 * so a test can be any buyer without an account.
 */
public final class TestTokens {

    public static final String KEY_ID = "rebut-test-only";

    private static final PrivateKey KEY = testKey();
    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();

    private TestTokens() {
    }

    public static String forBuyer(String buyerId) {
        return CACHE.computeIfAbsent(buyerId, id -> sign(id, Instant.now().plus(Duration.ofHours(1)), KEY));
    }

    /** The buyer id the gateway takes from a token: its subject. */
    public static String subject(String token) {
        String claims = new String(Base64.getUrlDecoder().decode(token.split("\\.")[1]), StandardCharsets.UTF_8);
        return Api.JSON.readTree(claims).path("sub").asString();
    }

    public static String expiredFor(String buyerId) {
        return sign(buyerId, Instant.now().minus(Duration.ofMinutes(5)), KEY);
    }

    /** A token that claims the test key's id and is signed with another key. */
    public static String forged(String buyerId, PrivateKey otherKey) {
        return sign(buyerId, Instant.now().plus(Duration.ofHours(1)), otherKey);
    }

    /**
     * An address for this name, sent as X-Forwarded-For. The public routes are limited per address and every test
     * runs from one machine, so without it the tests would share one bucket.
     */
    public static String address(String name) {
        int hash = name.hashCode();
        return "10." + (hash >>> 16 & 255) + "." + (hash >>> 8 & 255) + "." + (hash & 255);
    }

    private static String sign(String subject, Instant expires, PrivateKey key) {
        String header = Api.JSON.writeValueAsString(Map.of("alg", "RS256", "kid", KEY_ID));
        String claims = Api.JSON.writeValueAsString(Map.of("sub", subject, "iss", "rebut-identity",
                "aud", "rebut-gateway", "role", "USER", "jti", UUID.randomUUID().toString(),
                "iat", Instant.now().getEpochSecond(), "exp", expires.getEpochSecond()));
        String signed = encode(header.getBytes(StandardCharsets.UTF_8)) + "."
                + encode(claims.getBytes(StandardCharsets.UTF_8));
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(key);
            signature.update(signed.getBytes(StandardCharsets.US_ASCII));
            return signed + "." + encode(signature.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static PrivateKey testKey() {
        try (InputStream in = TestTokens.class.getResourceAsStream("/test-only-jwt-private-key.txt")) {
            String base64 = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .filter(line -> !line.startsWith("#"))
                    .collect(Collectors.joining());
            return KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
