package io.github.felixsimbolon.rebut.identity;

import java.time.Duration;

public final class TestSettings {

    private TestSettings() {
    }

    public static IdentityProperties defaults() {
        return new IdentityProperties("rebut-identity", "rebut-gateway", Duration.ofMinutes(15), Duration.ofMinutes(5),
                Duration.ofDays(7), new IdentityProperties.Keys(Duration.ofDays(30), Duration.ofMinutes(5)),
                new IdentityProperties.SignUp(20, Duration.ofMinutes(10)), new IdentityProperties.Internal(1000),
                new IdentityProperties.Admin("admin", ""));
    }
}
