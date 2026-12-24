package io.github.felixsimbolon.rebut.gateway;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param trustedProxies whose X-Forwarded-For is believed: addresses, CIDR ranges or host names
 */
@ConfigurationProperties("gateway")
public record GatewayProperties(
        @DefaultValue("http://order-service:8080") String orderUrl,
        @DefaultValue("http://inventory-service:8080") String inventoryUrl,
        @DefaultValue("http://identity-service:8080") String identityUrl,
        @DefaultValue List<String> trustedProxies) {
}
