package io.github.felixsimbolon.rebut.identity;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Token lifetimes, key rotation and the sign up limit. None of the values comes from a measurement. */
@ConfigurationProperties("identity")
public record IdentityProperties(
        @DefaultValue("rebut-identity") String issuer,
        @DefaultValue("rebut-gateway") String audience,
        @DefaultValue("15m") Duration accessTokenLifetime,
        @DefaultValue("5m") Duration simTokenLifetime,
        @DefaultValue("7d") Duration refreshTokenLifetime,
        @DefaultValue Keys keys,
        @DefaultValue SignUp signup,
        @DefaultValue Internal internal,
        @DefaultValue Admin admin) {

    /** {@code encryptionKey} is the master key the private signing keys are encrypted under, base64 of 32 bytes. */
    public record Keys(@DefaultValue("30d") Duration rotationInterval, @DefaultValue("5m") Duration retentionMargin,
            @DefaultValue("") String encryptionKey) {

        @Override
        public String toString() {
            // The record default would print the master key.
            return "Keys[rotationInterval=" + rotationInterval + ", retentionMargin=" + retentionMargin + "]";
        }
    }

    public record SignUp(@DefaultValue("20") int maxPerAddress, @DefaultValue("10m") Duration window) {
    }

    public record Internal(@DefaultValue("1000") int maxSubjects) {
    }

    /** The admin account created at startup when it does not exist. An empty password means none is created. */
    public record Admin(@DefaultValue("admin") String username, @DefaultValue("") String password) {
    }

    /** How long a retired key stays published: until every token it could have signed has expired, plus a margin. */
    public Duration keyRetention() {
        Duration longest = accessTokenLifetime.compareTo(simTokenLifetime) >= 0 ? accessTokenLifetime : simTokenLifetime;
        return longest.plus(keys.retentionMargin());
    }
}
