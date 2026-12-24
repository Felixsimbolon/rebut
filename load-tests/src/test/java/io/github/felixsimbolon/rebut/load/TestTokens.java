package io.github.felixsimbolon.rebut.load;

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
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/**
 * Signs tokens the way identity does, with the test-only key that docker-compose.load.yml makes the gateway trust,
 * so thousands of virtual buyers need no accounts and no password hashing.
 */
final class TestTokens {

    // Longer than any run, so no virtual buyer has to renew.
    private static final Duration LIFETIME = Duration.ofHours(24);
    private static final PrivateKey KEY = testKey();

    private TestTokens() {
    }

    /** The whole Authorization header value. */
    static String bearer(String buyerId) {
        long now = Instant.now().getEpochSecond();
        String header = "{\"alg\":\"RS256\",\"kid\":\"rebut-test-only\"}";
        String claims = "{\"sub\":\"" + buyerId + "\",\"iss\":\"rebut-identity\",\"aud\":\"rebut-gateway\","
                + "\"role\":\"USER\",\"jti\":\"" + UUID.randomUUID() + "\",\"iat\":" + now
                + ",\"exp\":" + (now + LIFETIME.toSeconds()) + "}";
        String signed = encode(header.getBytes(StandardCharsets.UTF_8)) + "."
                + encode(claims.getBytes(StandardCharsets.UTF_8));
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(KEY);
            signature.update(signed.getBytes(StandardCharsets.US_ASCII));
            return "Bearer " + signed + "." + encode(signature.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A client address for one virtual user, so the public routes do not count the whole run as one client. */
    static String address() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        return "10." + random.nextInt(256) + "." + random.nextInt(256) + "." + random.nextInt(256);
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
