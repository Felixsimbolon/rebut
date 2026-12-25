package io.github.felixsimbolon.rebut.gateway;

import io.lettuce.core.RedisURI;
import java.time.Duration;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;

/** The address of the Redis in {@code spring.data.redis}, for the clients the gateway builds itself. */
public final class RedisUris {

    private RedisUris() {
    }

    public static RedisURI of(DataRedisProperties redis, Duration timeout) {
        RedisURI.Builder uri = RedisURI.builder()
                .withHost(redis.getHost())
                .withPort(redis.getPort())
                .withDatabase(redis.getDatabase())
                .withTimeout(timeout);
        if (redis.getPassword() != null) {
            if (redis.getUsername() != null) {
                uri.withAuthentication(redis.getUsername(), redis.getPassword());
            } else {
                uri.withPassword(redis.getPassword().toCharArray());
            }
        }
        return uri.build();
    }
}
