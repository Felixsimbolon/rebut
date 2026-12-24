package io.github.felixsimbolon.rebut.identity.token;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.github.felixsimbolon.rebut.identity.IdentityProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** RS256 access tokens. The gateway verifies them with the public key alone and never calls back. */
@Component
public class TokenIssuer {

    /** A simulated buyer of the demo, not an account. */
    public static final String BUYER_SIM = "BUYER_SIM";

    public record Issued(String token, Instant expiresAt) {
    }

    /** Tokens of one batch, by subject; they all expire at {@code expiresAt}. */
    public record Batch(Map<String, String> tokens, Instant expiresAt) {
    }

    private final KeyRing keys;
    private final IdentityProperties properties;
    private final Clock clock;

    public TokenIssuer(KeyRing keys, IdentityProperties properties, Clock clock) {
        this.keys = keys;
        this.properties = properties;
        this.clock = clock;
    }

    public Issued access(String subject, String role) {
        RSAKey key = keys.active();
        Instant now = now();
        Instant expires = now.plus(properties.accessTokenLifetime());
        return new Issued(sign(key, signer(key), subject, role, now, expires), expires);
    }

    public Batch simulated(Collection<String> subjects) {
        RSAKey key = keys.active();
        JWSSigner signer = signer(key);
        Instant now = now();
        Duration lifetime = properties.simTokenLifetime();
        Instant expires = now.plus(lifetime);
        Map<String, String> tokens = new LinkedHashMap<>();
        for (String subject : subjects) {
            tokens.put(subject, sign(key, signer, subject, BUYER_SIM, now, expires));
        }
        return new Batch(tokens, expires);
    }

    /** Whole seconds, which is all a JWT keeps. */
    private Instant now() {
        return Instant.now(clock).truncatedTo(ChronoUnit.SECONDS);
    }

    private static JWSSigner signer(RSAKey key) {
        try {
            return new RSASSASigner(key);
        } catch (JOSEException e) {
            throw new IllegalStateException("The active key cannot sign", e);
        }
    }

    private String sign(RSAKey key, JWSSigner signer, String subject, String role, Instant now, Instant expires) {
        JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).type(JOSEObjectType.JWT).build();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(subject)
                .issuer(properties.issuer())
                .audience(properties.audience())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(expires))
                .jwtID(UUID.randomUUID().toString())
                .claim("role", role)
                .build();
        SignedJWT jwt = new SignedJWT(header, claims);
        try {
            jwt.sign(signer);
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not sign a token", e);
        }
        return jwt.serialize();
    }
}
