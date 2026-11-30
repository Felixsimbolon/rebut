package io.github.felixsimbolon.rebut.gateway;

import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;

import io.github.felixsimbolon.rebut.gateway.ratelimit.BucketKind;
import io.github.felixsimbolon.rebut.gateway.ratelimit.RateLimitFilter;
import io.github.felixsimbolon.rebut.gateway.waitingroom.OrderAdmission;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/** Only the buyer-facing endpoints are routed; anything else, such as /admin, is a 404 at the gateway. */
@Configuration(proxyBeanMethods = false)
class GatewayRoutes {

    /** The only route that needs an admission token, and only when the order is for a category with an open room. */
    @Bean
    RouterFunction<ServerResponse> orderPlaceRoute(GatewayProperties properties, RateLimitFilter rateLimit,
            OrderAdmission admission) {
        return route("order-place")
                .POST("/orders", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forBucket(BucketKind.WRITE))
                .filter(admission.requireToken())
                .before(uri(properties.orderUrl()))
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> orderPayRoute(GatewayProperties properties, RateLimitFilter rateLimit) {
        return route("order-pay")
                .POST("/orders/{orderId}/pay", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forBucket(BucketKind.WRITE))
                .before(uri(properties.orderUrl()))
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> orderCancelRoute(GatewayProperties properties, RateLimitFilter rateLimit) {
        return route("order-cancel")
                .POST("/orders/{orderId}/cancel", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forBucket(BucketKind.WRITE))
                .before(uri(properties.orderUrl()))
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> orderReadRoutes(GatewayProperties properties, RateLimitFilter rateLimit) {
        return route("order-read")
                .GET("/orders", http())
                .GET("/orders/{orderId}", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forBucket(BucketKind.READ))
                .before(uri(properties.orderUrl()))
                .build();
    }

    /** Anyone holding a payment code may pay it, but the gateway still needs a buyer id to count requests against. */
    @Bean
    RouterFunction<ServerResponse> paymentCodePayRoute(GatewayProperties properties, RateLimitFilter rateLimit) {
        return route("payment-code-pay")
                .POST("/payments/{code}/pay", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forBucket(BucketKind.WRITE))
                .before(uri(properties.orderUrl()))
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> paymentCodeReadRoute(GatewayProperties properties, RateLimitFilter rateLimit) {
        return route("payment-code-read")
                .GET("/payments/{code}", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forBucket(BucketKind.READ))
                .before(uri(properties.orderUrl()))
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> inventoryReadRoutes(GatewayProperties properties, RateLimitFilter rateLimit) {
        return route("inventory-read")
                .GET("/events", http())
                .GET("/events/{eventId}", http())
                .GET("/events/**", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forBucket(BucketKind.READ))
                .before(uri(properties.inventoryUrl()))
                .build();
    }
}
