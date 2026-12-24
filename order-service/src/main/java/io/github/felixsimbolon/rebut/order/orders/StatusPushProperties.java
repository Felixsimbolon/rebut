package io.github.felixsimbolon.rebut.order.orders;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** @param queueCapacity status messages that may wait for Redis; more are dropped, not held. A setting, not a measurement. */
@ConfigurationProperties("order.status-push")
public record StatusPushProperties(@DefaultValue("10000") int queueCapacity) {
}
