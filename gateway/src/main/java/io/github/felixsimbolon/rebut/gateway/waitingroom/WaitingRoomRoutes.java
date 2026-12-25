package io.github.felixsimbolon.rebut.gateway.waitingroom;

import io.github.felixsimbolon.rebut.gateway.ratelimit.BucketKind;
import io.github.felixsimbolon.rebut.gateway.ratelimit.RateLimitFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

@Configuration(proxyBeanMethods = false)
class WaitingRoomRoutes {

    /**
     * Must come before the proxied {@code GET /events/**} route, which would otherwise take the status request.
     * All three use the read bucket: joining is idempotent and waiting is the point of the room, and neither should use
     * up the small allowance for placing orders. A stream costs one read to open, however long it stays.
     */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    RouterFunction<ServerResponse> queueRoutes(QueueHandler handler, QueueStreamHandler streams,
            RateLimitFilter rateLimit, WaitingRoomProperties properties) {
        return RouterFunctions.route()
                .POST("/events/{eventId}/queue", handler::join)
                .GET("/events/{eventId}/queue/me", handler::me)
                .GET("/events/{eventId}/queue/me/stream", streams::stream)
                .filter(rateLimit.forBucket(BucketKind.READ))
                .filter(Problems.unavailableAs503(properties))
                .build();
    }

    /** Public, so that anyone can check a draw, not only a buyer; also ahead of {@code GET /events/**}. */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    RouterFunction<ServerResponse> drawRoute(QueueHandler handler, RateLimitFilter rateLimit,
            WaitingRoomProperties properties) {
        return RouterFunctions.route()
                .GET("/events/{eventId}/queue/draw", handler::draw)
                .filter(rateLimit.forBuyerOrAddress(BucketKind.READ))
                .filter(Problems.unavailableAs503(properties))
                .build();
    }
}
