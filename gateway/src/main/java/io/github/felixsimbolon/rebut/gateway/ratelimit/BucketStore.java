package io.github.felixsimbolon.rebut.gateway.ratelimit;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.redis.lettuce.cas.LettuceBasedProxyManager;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.ClientOptions.DisconnectedBehavior;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.TimeoutOptions;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import java.util.EnumMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Buyer buckets kept in Redis so every gateway instance counts the same requests.
 * The connection is opened in the background after startup or on first use, so the gateway starts even when
 * Redis is down. One failed call only lets that request through; after several in a row Redis is not tried
 * again for the retry interval, so an outage does not make every request wait for the timeout.
 */
@Component
class BucketStore implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(BucketStore.class);
    private static final String WARM_UP_BUYER = "warm-up";

    private final RedisClient client;
    private final RateLimitProperties properties;
    private final Map<BucketKind, BucketConfiguration> configurations = new EnumMap<>(BucketKind.class);
    private final Object failureLock = new Object();
    private volatile LettuceBasedProxyManager<String> proxyManager;
    private volatile long retryAtNanos = System.nanoTime();
    private volatile int failuresInARow;
    private long lastFailureNanos;

    BucketStore(DataRedisProperties redis, RateLimitProperties properties) {
        this.properties = properties;
        RedisURI.Builder uri = RedisURI.builder()
                .withHost(redis.getHost())
                .withPort(redis.getPort())
                .withDatabase(redis.getDatabase())
                .withTimeout(properties.redisConnectTimeout());
        if (redis.getPassword() != null) {
            if (redis.getUsername() != null) {
                uri.withAuthentication(redis.getUsername(), redis.getPassword());
            } else {
                uri.withPassword(redis.getPassword().toCharArray());
            }
        }
        client = RedisClient.create(uri.build());
        client.setOptions(ClientOptions.builder()
                .autoReconnect(true)
                // Commands queued while disconnected would wait out the whole timeout instead of failing at once.
                .disconnectedBehavior(DisconnectedBehavior.REJECT_COMMANDS)
                .socketOptions(SocketOptions.builder().connectTimeout(properties.redisConnectTimeout()).build())
                // The URI timeout above also bounds the connection handshake, so commands get their own, shorter one.
                .timeoutOptions(TimeoutOptions.enabled(properties.redisTimeout()))
                .build());
        for (BucketKind kind : BucketKind.values()) {
            RateLimitProperties.Limit limit = properties.limit(kind);
            configurations.put(kind, BucketConfiguration.builder()
                    .addLimit(Bandwidth.builder()
                            .capacity(limit.capacity())
                            .refillGreedy(limit.refillTokens(), limit.refillPeriod())
                            .build())
                    .build());
        }
    }

    /** Not tried at all: failures in a row are still inside the retry interval. Carries no stack trace on purpose. */
    static final class Skipped extends RuntimeException {
        Skipped() {
            super("Redis was unavailable recently", null, false, false);
        }
    }

    /** Without this the first requests after startup pay for the connection, class loading and the first script. */
    @EventListener(ApplicationReadyEvent.class)
    void warmUp() {
        Thread.ofVirtual().name("rate-limit-warm-up").start(() -> {
            try {
                tryConsume(BucketKind.WRITE, WARM_UP_BUYER);
            } catch (RuntimeException e) {
                log.debug("Rate limit warm-up did not reach Redis: {}", e.toString());
            }
        });
    }

    ConsumptionProbe tryConsume(BucketKind kind, String buyerId) {
        long startedNanos = System.nanoTime();
        try {
            ConsumptionProbe probe = proxyManager(startedNanos).builder()
                    .build(kind.label() + ":" + buyerId, configurations.get(kind))
                    .tryConsumeAndReturnRemaining(1);
            recordSuccess();
            return probe;
        } catch (Skipped e) {
            throw e;
        } catch (RuntimeException e) {
            recordFailure(startedNanos);
            throw e;
        }
    }

    private LettuceBasedProxyManager<String> proxyManager(long startedNanos) {
        if (System.nanoTime() - retryAtNanos < 0) {
            throw new Skipped();
        }
        LettuceBasedProxyManager<String> manager = proxyManager;
        if (manager == null) {
            synchronized (this) {
                manager = proxyManager;
                if (manager == null) {
                    // A request that waited on the lock must not pay for another connect after one failed since it began.
                    if (failedSince(startedNanos)) {
                        throw new Skipped();
                    }
                    manager = LettuceBasedProxyManager.builderFor(
                                    client.connect(RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE)))
                            .withExpirationStrategy(ExpirationAfterWriteStrategy
                                    .basedOnTimeForRefillingBucketUpToMax(properties.expiryMargin()))
                            .build();
                    proxyManager = manager;
                }
            }
        }
        return manager;
    }

    private void recordSuccess() {
        if (failuresInARow != 0) {
            synchronized (failureLock) {
                failuresInARow = 0;
            }
        }
    }

    /**
     * Calls already in flight when one failure was counted belong to the same incident, such as a GC pause that
     * times them all out together, so they do not count again. Only a call that began after the last counted
     * failure adds to the run.
     */
    private void recordFailure(long startedNanos) {
        synchronized (failureLock) {
            if (failuresInARow > 0 && startedNanos - lastFailureNanos < 0) {
                return;
            }
            lastFailureNanos = System.nanoTime();
            failuresInARow++;
            if (failuresInARow >= properties.consecutiveFailuresToSkip()) {
                retryAtNanos = lastFailureNanos + properties.redisRetryInterval().toNanos();
                log.warn("Rate limit store failed {} times in a row, not trying it for {}", failuresInARow,
                        properties.redisRetryInterval());
            }
        }
    }

    private boolean failedSince(long startedNanos) {
        synchronized (failureLock) {
            return failuresInARow > 0 && startedNanos - lastFailureNanos < 0;
        }
    }

    @Override
    public void destroy() {
        client.shutdown();
    }
}
