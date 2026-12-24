package io.github.felixsimbolon.rebut.identity.token;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.github.felixsimbolon.rebut.identity.IdentityProperties;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Checks a token this service issued, for GET /auth/me. The gateway has its own check. */
@Component
public class TokenReader {

    private final KeyRing keys;
    private final IdentityProperties properties;
    private final Clock clock;

    public TokenReader(KeyRing keys, IdentityProperties properties, Clock clock) {
        this.keys = keys;
        this.properties = properties;
        this.clock = clock;
    }

    /** The subject of a token that is signed by a published key, not expired and meant for the gateway. */
    public Optional<String> subject(String token) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm())) {
                return Optional.empty();
            }
            Optional<RSAKey> key = keys.published().stream()
                    .filter(k -> k.getKeyID().equals(jwt.getHeader().getKeyID())).findFirst();
            if (key.isEmpty() || !jwt.verify(new RSASSAVerifier(key.get()))) {
                return Optional.empty();
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Date expires = claims.getExpirationTime();
            if (expires == null || !Instant.now(clock).isBefore(expires.toInstant())
                    || !properties.issuer().equals(claims.getIssuer())
                    || !claims.getAudience().contains(properties.audience())) {
                return Optional.empty();
            }
            return Optional.ofNullable(claims.getSubject());
        } catch (ParseException | JOSEException e) {
            return Optional.empty();
        }
    }
}
