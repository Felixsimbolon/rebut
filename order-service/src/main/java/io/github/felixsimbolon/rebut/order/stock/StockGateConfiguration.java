package io.github.felixsimbolon.rebut.order.stock;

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
class StockGateConfiguration {

    /**
     * Spring's default keeps commands queued while Redis is away, so each buyer would wait out the whole timeout.
     * Rejecting at once lets the gate fail open quickly.
     */
    @Bean
    LettuceClientConfigurationBuilderCustomizer stockGateClientOptions(DataRedisProperties redis,
            StockGateProperties gate) {
        return builder -> builder.commandTimeout(gate.redisTimeout()).clientOptions(ClientOptions.builder()
                .autoReconnect(true)
                .disconnectedBehavior(DisconnectedBehavior.REJECT_COMMANDS)
                .socketOptions(SocketOptions.builder().connectTimeout(redis.getConnectTimeout()).build())
                .timeoutOptions(TimeoutOptions.enabled(gate.redisTimeout()))
                .build());
    }

    @Bean
    InventoryStock inventoryStock(StockGateProperties gate) {
        return new HttpInventoryStock(gate.inventoryUrl(), gate.inventoryTimeout());
    }
}
