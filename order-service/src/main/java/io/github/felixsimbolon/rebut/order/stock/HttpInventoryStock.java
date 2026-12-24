package io.github.felixsimbolon.rebut.order.stock;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Reads {@code GET /admin/categories/{id}/available}, an Inventory path the gateway does not route. */
final class HttpInventoryStock implements InventoryStock {

    record Available(UUID categoryId, int available, String kind) {
    }

    private final RestClient client;

    HttpInventoryStock(String baseUrl, Duration timeout) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(timeout).build());
        factory.setReadTimeout(timeout);
        this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    @Override
    public OptionalLong available(UUID categoryId) throws InventoryUnavailable {
        try {
            return client.get().uri("/admin/categories/{id}/available", categoryId)
                    .exchange((request, response) -> {
                        HttpStatusCode status = response.getStatusCode();
                        if (status.value() == 404) {
                            return OptionalLong.empty();
                        }
                        if (!status.is2xxSuccessful()) {
                            throw new RestClientException("Inventory answered " + status.value());
                        }
                        Available body = response.bodyTo(Available.class);
                        if (body == null) {
                            throw new RestClientException("Inventory sent no body");
                        }
                        // A reserved category has no counter: its seats decide.
                        return "RESERVED".equals(body.kind()) ? OptionalLong.empty() : OptionalLong.of(body.available());
                    });
        } catch (RestClientException e) {
            throw new InventoryUnavailable("Inventory did not give the available count of " + categoryId, e);
        }
    }
}
