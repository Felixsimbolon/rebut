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
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.stereotype.Component;

/**
 * Buyer buckets kept in Redis so every gateway instance counts the same requests.
 * The connection is opened on first use, so the gateway starts even when Redis is down. After a failure Redis
 * is not tried again for the retry interval, so an outage does not make every request wait for the timeout.
 */
@Component
class BucketStore implements DisposableBean {

    private final RedisClient client;
    private final RateLimitProperties properties;
    private final Map<BucketKind, BucketConfiguration> configurations = new EnumMap<>(BucketKind.class);
    private volatile LettuceBasedProxyManager<String> proxyManager;
    private volatile long retryAtNanos = System.nanoTime();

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

    /** Not tried at all: an earlier failure is still inside the retry interval. Carries no stack trace on purpose. */
    static final class Skipped extends RuntimeException {
        Skipped() {
            super("Redis was unavailable recently", null, false, false);
        }
    }

    ConsumptionProbe tryConsume(BucketKind kind, String buyerId) {
        LettuceBasedProxyManager<String> manager = proxyManager();
        try {
            return manager.builder()
                    .build(kind.label() + ":" + buyerId, configurations.get(kind))
                    .tryConsumeAndReturnRemaining(1);
        } catch (RuntimeException e) {
            startRetryInterval();
            throw e;
        }
    }

    private LettuceBasedProxyManager<String> proxyManager() {
        if (System.nanoTime() - retryAtNanos < 0) {
            throw new Skipped();
        }
        LettuceBasedProxyManager<String> manager = proxyManager;
        if (manager == null) {
            synchronized (this) {
                manager = proxyManager;
                if (manager == null) {
                    // Requests that waited on the lock must not each pay for another failed connect.
                    if (System.nanoTime() - retryAtNanos < 0) {
                        throw new Skipped();
                    }
                    try {
                        manager = LettuceBasedProxyManager.builderFor(
                                        client.connect(RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE)))
                                .withExpirationStrategy(ExpirationAfterWriteStrategy
                                        .basedOnTimeForRefillingBucketUpToMax(properties.expiryMargin()))
                                .build();
                    } catch (RuntimeException e) {
                        startRetryInterval();
                        throw e;
                    }
                    proxyManager = manager;
                }
            }
        }
        return manager;
    }

    private void startRetryInterval() {
        retryAtNanos = System.nanoTime() + properties.redisRetryInterval().toNanos();
    }

    @Override
    public void destroy() {
        client.shutdown();
    }
}
