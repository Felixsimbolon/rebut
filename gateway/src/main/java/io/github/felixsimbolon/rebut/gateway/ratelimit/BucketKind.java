package io.github.felixsimbolon.rebut.gateway.ratelimit;

import java.util.Locale;

/** Each buyer has one bucket per kind, so polling for status cannot use up the allowance for placing orders. */
public enum BucketKind {
    WRITE,
    READ;

    String label() {
        return name().toLowerCase(Locale.ROOT);
    }
}
