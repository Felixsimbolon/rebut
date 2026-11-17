package io.github.felixsimbolon.rebut.gateway;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("gateway")
public record GatewayProperties(
        @DefaultValue("http://order-service:8080") String orderUrl,
        @DefaultValue("http://inventory-service:8080") String inventoryUrl) {
}
