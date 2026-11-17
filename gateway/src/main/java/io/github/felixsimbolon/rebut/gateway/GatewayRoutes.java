package io.github.felixsimbolon.rebut.gateway;

import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/** Only the buyer-facing endpoints are routed; anything else, such as /admin, is a 404 at the gateway. */
@Configuration(proxyBeanMethods = false)
class GatewayRoutes {

    @Bean
    RouterFunction<ServerResponse> orderWriteRoutes(GatewayProperties properties) {
        return route("order-write")
                .POST("/orders", http())
                .POST("/orders/{orderId}/pay", http())
                .before(uri(properties.orderUrl()))
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> orderReadRoutes(GatewayProperties properties) {
        return route("order-read")
                .GET("/orders/{orderId}", http())
                .before(uri(properties.orderUrl()))
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> inventoryReadRoutes(GatewayProperties properties) {
        return route("inventory-read")
                .GET("/events/**", http())
                .before(uri(properties.inventoryUrl()))
                .build();
    }
}
