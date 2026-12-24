package io.github.felixsimbolon.rebut.identity;

import java.time.Duration;

public final class TestSettings {

    private TestSettings() {
    }

    /** 32 bytes of nothing secret, in base64. */
    public static final String MASTER_KEY = "dGVzdC1vbmx5LW1hc3Rlci1rZXktMDAwMDAwMDAwMDA=";

    public static IdentityProperties defaults() {
        return withMasterKey(MASTER_KEY);
    }

    public static IdentityProperties withMasterKey(String masterKey) {
        return new IdentityProperties("rebut-identity", "rebut-gateway", Duration.ofMinutes(15), Duration.ofMinutes(5),
                Duration.ofDays(7), new IdentityProperties.Keys(Duration.ofDays(30), Duration.ofMinutes(5), masterKey),
                new IdentityProperties.SignUp(20, Duration.ofMinutes(10)), new IdentityProperties.Internal(1000),
                new IdentityProperties.Admin("admin", ""));
    }
}
