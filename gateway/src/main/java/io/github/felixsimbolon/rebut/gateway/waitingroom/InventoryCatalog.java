package io.github.felixsimbolon.rebut.gateway.waitingroom;

import io.github.felixsimbolon.rebut.gateway.GatewayProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads an event's category list from Inventory over the internal URL, where it is cached briefly. */
@Component
class InventoryCatalog {

    record Category(String id, int available) {
    }

    static final class EventNotFound extends RuntimeException {
        EventNotFound(String eventId) {
            super("Inventory has no event " + eventId);
        }
    }

    static final class Unavailable extends RuntimeException {
        Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final HttpClient client;
    private final String baseUrl;
    private final WaitingRoomProperties properties;
    private final JsonMapper mapper;

    InventoryCatalog(GatewayProperties gateway, WaitingRoomProperties properties, JsonMapper mapper) {
        this.baseUrl = gateway.inventoryUrl();
        this.properties = properties;
        this.mapper = mapper;
        this.client = HttpClient.newBuilder().connectTimeout(properties.inventoryTimeout()).build();
    }

    List<Category> categories(String eventId) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/events/" + eventId + "/categories"))
                .timeout(properties.inventoryTimeout()).GET().build();
        HttpResponse<String> response;
        try {
            response = client.send(request, BodyHandlers.ofString());
        } catch (IOException e) {
            throw new Unavailable("Inventory did not answer", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unavailable("Interrupted while reading Inventory", e);
        }
        if (response.statusCode() == 404) {
            throw new EventNotFound(eventId);
        }
        if (response.statusCode() != 200) {
            throw new Unavailable("Inventory answered " + response.statusCode(), null);
        }
        JsonNode list;
        try {
            list = mapper.readTree(response.body());
        } catch (JacksonException e) {
            throw new Unavailable("Inventory's category list could not be read", e);
        }
        if (!list.isArray()) {
            throw new Unavailable("Inventory's category list is not an array", null);
        }
        List<Category> categories = new ArrayList<>();
        for (JsonNode category : list) {
            categories.add(new Category(category.path("id").asString(""), category.path("available").asInt(-1)));
        }
        return categories;
    }
}
