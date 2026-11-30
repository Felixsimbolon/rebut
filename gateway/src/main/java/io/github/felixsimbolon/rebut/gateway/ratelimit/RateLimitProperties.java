package io.github.felixsimbolon.rebut.gateway.ratelimit;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Values come from application.yml.
 *
 * @param write           bucket for POST /orders, POST /orders/{id}/pay, POST /orders/{id}/cancel and POST /payments/{code}/pay
 * @param read            bucket for the GET routes
 * @param redisConnectTimeout longest a request waits for the Redis connection to open before it is let through
 * @param redisTimeout    longest a request waits for one Redis command before it is let through
 * @param consecutiveFailuresToSkip how many failed calls in a row switch Redis off; one failed call only lets that request through
 * @param redisRetryInterval once Redis is switched off, how long requests skip it before it is tried again
 * @param expiryMargin    how long after a bucket is full again Redis keeps it, then drops it
 */
@ConfigurationProperties("gateway.rate-limit")
public record RateLimitProperties(Limit write, Limit read, Duration redisConnectTimeout, Duration redisTimeout,
        int consecutiveFailuresToSkip, Duration redisRetryInterval, Duration expiryMargin) {

    /** A bucket holds up to {@code capacity} requests and gets {@code refillTokens} back every {@code refillPeriod}. */
    public record Limit(long capacity, long refillTokens, Duration refillPeriod) {
    }

    Limit limit(BucketKind kind) {
        return kind == BucketKind.WRITE ? write : read;
    }
}
