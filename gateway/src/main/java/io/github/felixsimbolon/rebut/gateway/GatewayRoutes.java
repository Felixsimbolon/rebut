package io.github.felixsimbolon.rebut.gateway;

import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;

import io.github.felixsimbolon.rebut.gateway.ratelimit.BucketKind;
import io.github.felixsimbolon.rebut.gateway.ratelimit.RateLimitFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/** Only the buyer-facing endpoints are routed; anything else, such as /admin, is a 404 at the gateway. */
@Configuration(proxyBeanMethods = false)
class GatewayRoutes {

    @Bean
    RouterFunction<ServerResponse> orderWriteRoutes(GatewayProperties properties, RateLimitFilter rateLimit) {
        return route("order-write")
                .POST("/orders", http())
                .POST("/orders/{orderId}/pay", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forBucket(BucketKind.WRITE))
                .before(uri(properties.orderUrl()))
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> orderReadRoutes(GatewayProperties properties, RateLimitFilter rateLimit) {
        return route("order-read")
                .GET("/orders/{orderId}", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forBucket(BucketKind.READ))
                .before(uri(properties.orderUrl()))
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> inventoryReadRoutes(GatewayProperties properties, RateLimitFilter rateLimit) {
        return route("inventory-read")
                .GET("/events/**", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forBucket(BucketKind.READ))
                .before(uri(properties.inventoryUrl()))
                .build();
    }
}
