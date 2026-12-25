package io.github.felixsimbolon.rebut.gateway;

import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;

import io.github.felixsimbolon.rebut.gateway.ratelimit.BucketKind;
import io.github.felixsimbolon.rebut.gateway.ratelimit.RateLimitFilter;
import io.github.felixsimbolon.rebut.gateway.waitingroom.OrderAdmission;
import io.github.felixsimbolon.rebut.gateway.waitingroom.OrderHealth;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Only the buyer-facing endpoints are routed; anything else, such as /admin, is a 404 at the gateway. Who a request
 * is from is settled before this, by the identity filter.
 */
@Configuration(proxyBeanMethods = false)
class GatewayRoutes {

    /** The only route that needs an admission token, and only when the order is for a category with an open room. */
    @Bean
    RouterFunction<ServerResponse> orderPlaceRoute(GatewayProperties properties, RateLimitFilter rateLimit,
            OrderAdmission admission, OrderHealth health) {
        return route("order-place")
                .POST("/orders", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forBucket(BucketKind.WRITE))
                .filter(admission.requireToken())
                .filter(health.measure())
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

    /** A buyer's tickets and resale purchases, counted per buyer like orders. */
    @Bean
    RouterFunction<ServerResponse> ticketReadRoutes(GatewayProperties properties, RateLimitFilter rateLimit) {
        return route("ticket-read")
                .GET("/tickets", http())
                .GET("/resales", http())
                .GET("/resales/{resaleId}", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forBucket(BucketKind.READ))
                .before(uri(properties.orderUrl()))
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> ticketWriteRoutes(GatewayProperties properties, RateLimitFilter rateLimit) {
        return route("ticket-write")
                .POST("/tickets/{ticketId}/transfer", http())
                .POST("/tickets/{ticketId}/transfer/cancel", http())
                .POST("/tickets/{ticketId}/listing", http())
                .POST("/tickets/{ticketId}/listing/cancel", http())
                .POST("/tickets/claim", http())
                .POST("/listings/{listingId}/reserve", http())
                .POST("/resales/{resaleId}/pay", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forBucket(BucketKind.WRITE))
                .before(uri(properties.orderUrl()))
                .build();
    }

    /**
     * Resale listings belong to an event but live in Order, so this has to come before the {@code GET /events/**}
     * route to Inventory.
     */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    RouterFunction<ServerResponse> listingReadRoute(GatewayProperties properties, RateLimitFilter rateLimit) {
        return route("listing-read")
                .GET("/events/{eventId}/listings", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forClientAddress(BucketKind.READ))
                .before(uri(properties.orderUrl()))
                .build();
    }

    /** Anyone holding a payment code may pay it, so the request is counted against the client's address. */
    @Bean
    RouterFunction<ServerResponse> paymentCodePayRoute(GatewayProperties properties, RateLimitFilter rateLimit) {
        return route("payment-code-pay")
                .POST("/payments/{code}/pay", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forClientAddress(BucketKind.WRITE))
                .before(uri(properties.orderUrl()))
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> paymentCodeReadRoute(GatewayProperties properties, RateLimitFilter rateLimit) {
        return route("payment-code-read")
                .GET("/payments/{code}", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forClientAddress(BucketKind.READ))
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
                .filter(rateLimit.forClientAddress(BucketKind.READ))
                .before(uri(properties.inventoryUrl()))
                .build();
    }

    /** The account calls. Identity's other paths, the token mint among them, are not routed. */
    @Bean
    RouterFunction<ServerResponse> identityWriteRoutes(GatewayProperties properties, RateLimitFilter rateLimit) {
        return route("identity-write")
                .POST("/auth/signup", http())
                .POST("/auth/login", http())
                .POST("/auth/refresh", http())
                .POST("/auth/logout", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forClientAddress(BucketKind.WRITE))
                .before(uri(properties.identityUrl()))
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> identityReadRoute(GatewayProperties properties, RateLimitFilter rateLimit) {
        return route("identity-read")
                .GET("/auth/me", http())
                .filter(UpstreamErrors.filter())
                .filter(rateLimit.forClientAddress(BucketKind.READ))
                .before(uri(properties.identityUrl()))
                .build();
    }
}
