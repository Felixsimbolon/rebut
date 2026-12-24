package io.github.felixsimbolon.rebut.identity.token;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.github.felixsimbolon.rebut.identity.MovingClock;
import io.github.felixsimbolon.rebut.identity.TestSettings;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class TokenTests {

    private final MovingClock clock = new MovingClock();
    private final KeyRing keys = keyRing();

    private KeyRing keyRing() {
        return new KeyRing(new TestSigningKeys(), new KeyCipher(TestSettings.defaults()), TestSettings.defaults(), clock);
    }
    private final TokenIssuer issuer = new TokenIssuer(keys, TestSettings.defaults(), clock);
    private final TokenReader reader = new TokenReader(keys, TestSettings.defaults(), clock);

    @Test
    void anAccessTokenCarriesTheClaimsAndTheKeyIdAndVerifiesWithThePublishedKey() throws Exception {
        TokenIssuer.Issued issued = issuer.access("user-1", "ADMIN");

        SignedJWT jwt = SignedJWT.parse(issued.token());
        assertThat(jwt.getHeader().getAlgorithm().getName()).isEqualTo("RS256");
        assertThat(jwt.getHeader().getKeyID()).isEqualTo(keys.active().getKeyID());
        assertThat(jwt.verify(new RSASSAVerifier(keys.published().getFirst()))).isTrue();
        JWTClaimsSet claims = jwt.getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo("user-1");
        assertThat(claims.getIssuer()).isEqualTo("rebut-identity");
        assertThat(claims.getAudience()).containsExactly("rebut-gateway");
        assertThat(claims.getStringClaim("role")).isEqualTo("ADMIN");
        assertThat(claims.getJWTID()).isNotBlank();
        assertThat(Duration.between(claims.getIssueTime().toInstant(), claims.getExpirationTime().toInstant()))
                .isEqualTo(Duration.ofMinutes(15));
        assertThat(issued.expiresAt()).isEqualTo(claims.getExpirationTime().toInstant());
    }

    @Test
    void simulatedTokensAreShortLivedAndMarkedAsSuch() throws Exception {
        TokenIssuer.Batch batch = issuer.simulated(List.of("rush-a", "you-b"));

        assertThat(batch.tokens()).containsOnlyKeys("rush-a", "you-b");
        JWTClaimsSet claims = SignedJWT.parse(batch.tokens().get("rush-a")).getJWTClaimsSet();
        assertThat(claims.getStringClaim("role")).isEqualTo("BUYER_SIM");
        assertThat(Duration.between(claims.getIssueTime().toInstant(), claims.getExpirationTime().toInstant()))
                .isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void theReaderTakesATokenOfARetiredKeyAndRefusesAnExpiredOrTamperedOne() {
        String token = issuer.access("user-1", "USER").token();
        keys.rotate();

        assertThat(reader.subject(token)).contains("user-1");
        assertThat(reader.subject(token.substring(0, token.length() - 4) + "AAAA")).isEmpty();
        assertThat(reader.subject("not a token")).isEmpty();
        clock.advance(Duration.ofMinutes(15));
        assertThat(reader.subject(token)).isEmpty();
    }

    @Test
    void theReaderRefusesATokenOfARevokedKey() {
        String token = issuer.access("user-1", "USER").token();

        keys.revoke(keys.active().getKeyID());

        assertThat(reader.subject(token)).isEmpty();
    }

    @Test
    void theReaderRefusesATokenOfAKeyItNeverHad() {
        KeyRing other = keyRing();
        String foreign = new TokenIssuer(other, TestSettings.defaults(), clock).access("user-1", "USER").token();

        assertThat(reader.subject(foreign)).isEmpty();
    }
}
