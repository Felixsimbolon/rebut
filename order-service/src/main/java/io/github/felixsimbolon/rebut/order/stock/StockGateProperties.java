package io.github.felixsimbolon.rebut.order.stock;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Pattern B: a Redis counter in front of Inventory. Every value except {@code enabled} is a setting, not a measurement.
 *
 * @param enabled                   off means Pattern A: no Redis call is made at all
 * @param idempotencyMarkTtl        how long a passed Idempotency-Key is remembered, so a retry inside it does not take twice
 * @param redisTimeout              longest one gate command waits for Redis before the buyer is let through
 * @param consecutiveFailuresToSkip failed calls in a row after which Redis is not tried for {@code redisRetryInterval}
 * @param redisRetryInterval        how long the gate leaves Redis alone after that
 * @param reconcileInterval         how often the counters are compared with Inventory; one instance acts per interval
 * @param inventoryUrl              where the reconciliation reads one category's available count
 * @param inventoryTimeout          longest one read of Inventory may take
 */
@ConfigurationProperties("order.stock-gate")
public record StockGateProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("10m") Duration idempotencyMarkTtl,
        @DefaultValue("500ms") Duration redisTimeout,
        @DefaultValue("3") int consecutiveFailuresToSkip,
        @DefaultValue("2s") Duration redisRetryInterval,
        @DefaultValue("5s") Duration reconcileInterval,
        @DefaultValue("http://localhost:8081") String inventoryUrl,
        @DefaultValue("2s") Duration inventoryTimeout) {
}
