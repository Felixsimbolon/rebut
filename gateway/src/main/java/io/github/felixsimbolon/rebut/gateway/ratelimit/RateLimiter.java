package io.github.felixsimbolon.rebut.gateway.ratelimit;

import io.github.bucket4j.ConsumptionProbe;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Fails open: when Redis cannot answer, the request goes through unlimited rather than being refused. */
@Component
class RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);

    /** @param retryAfterSeconds whole seconds until a request of this kind would be allowed; 0 when allowed */
    record Decision(boolean allowed, long retryAfterSeconds) {
        static final Decision ALLOWED = new Decision(true, 0);
    }

    private final BucketStore buckets;
    private final Map<BucketKind, Counter> allowed = new EnumMap<>(BucketKind.class);
    private final Map<BucketKind, Counter> limited = new EnumMap<>(BucketKind.class);
    private final Counter failedOpen;
    private final long warnIntervalNanos;
    private final AtomicLong nextWarnNanos = new AtomicLong(System.nanoTime());

    RateLimiter(BucketStore buckets, RateLimitProperties properties, MeterRegistry registry) {
        this.buckets = buckets;
        this.warnIntervalNanos = properties.redisRetryInterval().toNanos();
        failedOpen = Counter.builder("gateway.ratelimit.failopen")
                .description("Requests let through unlimited because Redis could not answer")
                .register(registry);
        for (BucketKind kind : BucketKind.values()) {
            allowed.put(kind, decisions(registry, kind, "allowed"));
            limited.put(kind, decisions(registry, kind, "limited"));
        }
    }

    Decision check(BucketKind kind, String buyerId) {
        ConsumptionProbe probe;
        try {
            probe = buckets.tryConsume(kind, buyerId);
        } catch (BucketStore.Skipped e) {
            failedOpen.increment();
            return Decision.ALLOWED;
        } catch (RuntimeException e) {
            failedOpen.increment();
            if (shouldWarn()) {
                log.warn("Rate limit store failed, letting requests through unlimited until it is retried", e);
            }
            return Decision.ALLOWED;
        }
        if (probe.isConsumed()) {
            allowed.get(kind).increment();
            return Decision.ALLOWED;
        }
        limited.get(kind).increment();
        long seconds = Math.ceilDiv(probe.getNanosToWaitForRefill(), TimeUnit.SECONDS.toNanos(1));
        return new Decision(false, Math.max(1, seconds));
    }

    private boolean shouldWarn() {
        long now = System.nanoTime();
        long next = nextWarnNanos.get();
        return now - next >= 0 && nextWarnNanos.compareAndSet(next, now + warnIntervalNanos);
    }

    private static Counter decisions(MeterRegistry registry, BucketKind kind, String outcome) {
        return Counter.builder("gateway.ratelimit.decisions")
                .description("Rate limit decisions by bucket and outcome")
                .tag("bucket", kind.label())
                .tag("outcome", outcome)
                .register(registry);
    }
}
