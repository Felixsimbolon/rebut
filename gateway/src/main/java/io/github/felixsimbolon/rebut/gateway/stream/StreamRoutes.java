package io.github.felixsimbolon.rebut.gateway.stream;

import io.github.felixsimbolon.rebut.gateway.ratelimit.BucketKind;
import io.github.felixsimbolon.rebut.gateway.ratelimit.RateLimitFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

@Configuration(proxyBeanMethods = false)
class StreamRoutes {

    /** A buyer route like the rest of {@code /orders/**}; opening a stream costs one read, however long it stays. */
    @Bean
    RouterFunction<ServerResponse> orderStreamRoute(OrderStreamHandler handler, RateLimitFilter rateLimit) {
        return RouterFunctions.route()
                .GET("/orders/{orderId}/stream", handler::stream)
                .filter(rateLimit.forBucket(BucketKind.READ))
                .build();
    }
}
