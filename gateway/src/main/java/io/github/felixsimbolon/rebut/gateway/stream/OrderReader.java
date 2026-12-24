package io.github.felixsimbolon.rebut.gateway.stream;

import io.github.felixsimbolon.rebut.gateway.GatewayProperties;
import io.github.felixsimbolon.rebut.gateway.ratelimit.RateLimitFilter;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Reads one order from Order as the buyer's own {@code GET /orders/{id}} would, so only its buyer learns about it. */
@Component
class OrderReader {

    private static final Logger log = LoggerFactory.getLogger(OrderReader.class);

    /**
     * @param httpStatus Order's answer, or 503 when it gave none
     * @param body       Order's answer as sent, for a refusal to pass on
     * @param status     the order's status, only with httpStatus 200
     */
    record Reply(int httpStatus, String body, String status) {
    }

    private static final Reply NO_ANSWER = new Reply(503, null, null);

    private final RestClient client;
    private final JsonMapper mapper;

    OrderReader(RestClient.Builder builder, GatewayProperties gateway, StreamProperties properties,
            JsonMapper mapper) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.orderTimeout())
                .build());
        factory.setReadTimeout(properties.orderTimeout());
        // The auto-configured builder carries the trace on to Order.
        this.client = builder.baseUrl(gateway.orderUrl()).requestFactory(factory).build();
        this.mapper = mapper;
    }

    Reply read(UUID orderId, String buyerId) {
        try {
            return client.get()
                    .uri("/orders/{orderId}", orderId)
                    .header(RateLimitFilter.BUYER_HEADER, buyerId)
                    .exchange((request, response) -> {
                        int code = response.getStatusCode().value();
                        String body = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
                        if (code != 200) {
                            return new Reply(code, body, null);
                        }
                        return new Reply(code, body, statusOf(body));
                    });
        } catch (RestClientException e) {
            log.debug("Could not read order {}: {}", orderId, e.getMostSpecificCause().toString());
            return NO_ANSWER;
        }
    }

    private String statusOf(String body) throws IOException {
        try {
            String status = mapper.readTree(body).path("status").asString("");
            if (status.isEmpty()) {
                throw new IOException("An order without a status");
            }
            return status;
        } catch (JacksonException e) {
            throw new IOException("Order's answer could not be read", e);
        }
    }
}
