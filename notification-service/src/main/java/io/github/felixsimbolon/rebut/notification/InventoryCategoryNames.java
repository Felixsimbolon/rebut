package io.github.felixsimbolon.rebut.notification;

import java.net.http.HttpClient;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Reads the name from {@code GET /admin/categories/{id}/available}, an Inventory path the gateway does not route.
 * A failed lookup only costs the name in the mail, so it never fails the job.
 */
@Component
class InventoryCategoryNames implements CategoryNames {

    private static final Logger log = LoggerFactory.getLogger(InventoryCategoryNames.class);

    record Category(UUID categoryId, String name) {
    }

    private final RestClient client;

    InventoryCategoryNames(NotificationProperties properties) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(properties.inventoryTimeout()).build());
        factory.setReadTimeout(properties.inventoryTimeout());
        this.client = RestClient.builder().baseUrl(properties.inventoryUrl()).requestFactory(factory).build();
    }

    @Override
    public Optional<String> nameOf(UUID categoryId) {
        if (categoryId == null) {
            return Optional.empty();
        }
        try {
            Category category = client.get().uri("/admin/categories/{id}/available", categoryId)
                    .retrieve().body(Category.class);
            return category == null || category.name() == null || category.name().isBlank()
                    ? Optional.empty() : Optional.of(category.name());
        } catch (RestClientException e) {
            log.info("category name not found for the mail, using its id: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
