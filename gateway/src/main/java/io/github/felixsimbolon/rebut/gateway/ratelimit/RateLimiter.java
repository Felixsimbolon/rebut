package io.github.felixsimbolon.rebut.gateway.ratelimit;

import io.github.bucket4j.ConsumptionProbe;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

@Component
class RateLimiter {

    /** @param retryAfterSeconds whole seconds until a request of this kind would be allowed; 0 when allowed */
    record Decision(boolean allowed, long retryAfterSeconds) {
        static final Decision ALLOWED = new Decision(true, 0);
    }

    private final BucketStore buckets;
    private final Map<BucketKind, Counter> allowed = new EnumMap<>(BucketKind.class);
    private final Map<BucketKind, Counter> limited = new EnumMap<>(BucketKind.class);

    RateLimiter(BucketStore buckets, MeterRegistry registry) {
        this.buckets = buckets;
        for (BucketKind kind : BucketKind.values()) {
            allowed.put(kind, decisions(registry, kind, "allowed"));
            limited.put(kind, decisions(registry, kind, "limited"));
        }
    }

    Decision check(BucketKind kind, String buyerId) {
        ConsumptionProbe probe = buckets.tryConsume(kind, buyerId);
        if (probe.isConsumed()) {
            allowed.get(kind).increment();
            return Decision.ALLOWED;
        }
        limited.get(kind).increment();
        long seconds = Math.ceilDiv(probe.getNanosToWaitForRefill(), TimeUnit.SECONDS.toNanos(1));
        return new Decision(false, Math.max(1, seconds));
    }

    private static Counter decisions(MeterRegistry registry, BucketKind kind, String outcome) {
        return Counter.builder("gateway.ratelimit.decisions")
                .description("Rate limit decisions by bucket and outcome")
                .tag("bucket", kind.label())
                .tag("outcome", outcome)
                .register(registry);
    }
}
