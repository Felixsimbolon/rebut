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
 * The connection is opened on first use, so the gateway starts even when Redis is down.
 */
@Component
class BucketStore implements DisposableBean {

    private final RedisClient client;
    private final RateLimitProperties properties;
    private final Map<BucketKind, BucketConfiguration> configurations = new EnumMap<>(BucketKind.class);
    private volatile LettuceBasedProxyManager<String> proxyManager;

    BucketStore(DataRedisProperties redis, RateLimitProperties properties) {
        this.properties = properties;
        RedisURI.Builder uri = RedisURI.builder()
                .withHost(redis.getHost())
                .withPort(redis.getPort())
                .withDatabase(redis.getDatabase())
                .withTimeout(properties.redisTimeout());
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

    ConsumptionProbe tryConsume(BucketKind kind, String buyerId) {
        return proxyManager().builder()
                .build(kind.label() + ":" + buyerId, configurations.get(kind))
                .tryConsumeAndReturnRemaining(1);
    }

    private LettuceBasedProxyManager<String> proxyManager() {
        LettuceBasedProxyManager<String> manager = proxyManager;
        if (manager == null) {
            synchronized (this) {
                manager = proxyManager;
                if (manager == null) {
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

    @Override
    public void destroy() {
        client.shutdown();
    }
}
