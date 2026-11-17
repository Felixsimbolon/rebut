package io.github.felixsimbolon.rebut.gateway.ratelimit;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Values come from application.yml.
 *
 * @param write           bucket for POST /orders and POST /orders/{id}/pay
 * @param read            bucket for the GET routes
 * @param redisConnectTimeout longest a request waits for the Redis connection to open before it is let through
 * @param redisTimeout    longest a request waits for one Redis command before it is let through
 * @param redisRetryInterval after a Redis failure, how long requests skip Redis before it is tried again
 * @param expiryMargin    how long after a bucket is full again Redis keeps it, then drops it
 */
@ConfigurationProperties("gateway.rate-limit")
public record RateLimitProperties(Limit write, Limit read, Duration redisConnectTimeout, Duration redisTimeout,
        Duration redisRetryInterval, Duration expiryMargin) {

    /** A bucket holds up to {@code capacity} requests and gets {@code refillTokens} back every {@code refillPeriod}. */
    public record Limit(long capacity, long refillTokens, Duration refillPeriod) {
    }

    Limit limit(BucketKind kind) {
        return kind == BucketKind.WRITE ? write : read;
    }
}
