package io.github.felixsimbolon.rebut.order;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Placeholder defaults until the stage 5 load test gives real numbers. */
@ConfigurationProperties("order")
public record OrderProperties(@DefaultValue("4") int maxTicketsPerOrder) {
}
