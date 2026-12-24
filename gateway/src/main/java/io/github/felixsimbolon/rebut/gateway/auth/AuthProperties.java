package io.github.felixsimbolon.rebut.gateway.auth;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The durations are starting values, not measured.
 *
 * @param jwksUrl                where the signing keys are read; blank means identity's well known address
 * @param clockSkew              how long past its expiry a token is still accepted, for clocks that disagree
 * @param jwksMinRefetchInterval a token with an unknown key id causes at most one fetch in this time
 * @param jwksMaxAge             the keys are read again after this, so a key identity dropped stops working here
 * @param extraPublicKeys        more keys to trust, as PEM or JWKS files; only the test setups set this
 */
@ConfigurationProperties("gateway.auth")
public record AuthProperties(
        @DefaultValue("rebut-identity") String issuer,
        @DefaultValue("rebut-gateway") String audience,
        String jwksUrl,
        @DefaultValue("5s") Duration clockSkew,
        @DefaultValue("3s") Duration jwksMinRefetchInterval,
        @DefaultValue("5m") Duration jwksMaxAge,
        @DefaultValue("2s") Duration jwksTimeout,
        @DefaultValue List<String> extraPublicKeys) {
}
