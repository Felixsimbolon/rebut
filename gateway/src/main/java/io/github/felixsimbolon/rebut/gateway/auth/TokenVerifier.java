package io.github.felixsimbolon.rebut.gateway.auth;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.interfaces.RSAPublicKey;
import java.text.ParseException;
import java.time.Instant;
import java.util.Date;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Accepts only what identity signs: RS256, a known key id, this issuer and audience, and not expired. */
@Component
class TokenVerifier {

    static final class InvalidToken extends Exception {
        private InvalidToken() {
            super("The token is not valid");
        }
    }

    // The subject becomes a header value and part of Redis keys, so it is held to the queue's limit for buyer ids.
    private static final Pattern SUBJECT = Pattern.compile("[\\x21-\\x7e]{1,128}");

    private final IssuerKeys keys;
    private final AuthProperties properties;

    TokenVerifier(IssuerKeys keys, AuthProperties properties) {
        this.keys = keys;
        this.properties = properties;
    }

    String subject(String token) throws InvalidToken, IssuerKeys.Unavailable {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            // The algorithm is fixed here, never taken from the token.
            if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm()) || jwt.getHeader().getKeyID() == null) {
                throw new InvalidToken();
            }
            RSAPublicKey key = keys.find(jwt.getHeader().getKeyID());
            if (key == null || !jwt.verify(new RSASSAVerifier(key))) {
                throw new InvalidToken();
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            if (!isCurrent(claims) || !properties.issuer().equals(claims.getIssuer())
                    || !claims.getAudience().contains(properties.audience())) {
                throw new InvalidToken();
            }
            String subject = claims.getSubject();
            if (subject == null || !SUBJECT.matcher(subject).matches()) {
                throw new InvalidToken();
            }
            return subject;
        } catch (ParseException | JOSEException e) {
            throw new InvalidToken();
        }
    }

    /** A token without an expiry is refused: it could never be taken back. */
    private boolean isCurrent(JWTClaimsSet claims) {
        Instant now = Instant.now();
        Date expires = claims.getExpirationTime();
        Date notBefore = claims.getNotBeforeTime();
        return expires != null && now.isBefore(expires.toInstant().plus(properties.clockSkew()))
                && (notBefore == null || !now.plus(properties.clockSkew()).isBefore(notBefore.toInstant()));
    }
}
