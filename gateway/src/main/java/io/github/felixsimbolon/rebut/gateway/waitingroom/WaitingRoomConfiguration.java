package io.github.felixsimbolon.rebut.gateway.waitingroom;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.ClientOptions.DisconnectedBehavior;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.TimeoutOptions;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class WaitingRoomConfiguration {

    /**
     * Spring's default keeps commands queued while Redis is away, so each request would wait out the whole timeout
     * before the 503. Rejecting at once makes the room fail closed quickly.
     */
    @Bean
    LettuceClientConfigurationBuilderCustomizer waitingRoomClientOptions(DataRedisProperties redis,
            WaitingRoomProperties room) {
        return builder -> builder.commandTimeout(room.redisTimeout()).clientOptions(ClientOptions.builder()
                .autoReconnect(true)
                .disconnectedBehavior(DisconnectedBehavior.REJECT_COMMANDS)
                .socketOptions(SocketOptions.builder().connectTimeout(redis.getConnectTimeout()).build())
                .timeoutOptions(TimeoutOptions.enabled(room.redisTimeout()))
                .build());
    }
}
