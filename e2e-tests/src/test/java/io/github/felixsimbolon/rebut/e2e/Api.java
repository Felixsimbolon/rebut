package io.github.felixsimbolon.rebut.e2e;

import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class Api {

    static final JsonMapper JSON = JsonMapper.builder().build();

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private static final Duration PLACE_ORDER_DEADLINE = Duration.ofSeconds(120);
    private static final Duration RETRY_PAUSE = Duration.ofMillis(500);

    record Category(UUID eventId, UUID categoryId) {
    }

    private Api() {
    }

    static HttpClient http() {
        return HTTP;
    }

    static Category createCategory(int total) {
        JsonNode event = post(Stack.INVENTORY + "/admin/events", Map.of("name", "e2e-" + UUID.randomUUID()), 201);
        UUID eventId = UUID.fromString(event.path("id").asString());
        JsonNode category = post(Stack.INVENTORY + "/admin/events/" + eventId + "/categories",
                Map.of("name", "general", "total", total, "price", 150_000), 201);
        return new Category(eventId, UUID.fromString(category.path("id").asString()));
    }

    /**
     * Sends the same buyer, key and body until the order is accepted, because a service may be down on purpose.
     * Repeating is safe only because the key makes the order idempotent.
     */
    static UUID placeOrder(String buyerId, String key, UUID categoryId, int quantity) {
        String body = JSON.writeValueAsString(Map.of("categoryId", categoryId, "quantity", quantity));
        HttpRequest request = HttpRequest.newBuilder(URI.create(Stack.ORDER + "/orders"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("X-Buyer-Id", buyerId)
                .header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        Instant giveUp = Instant.now().plus(PLACE_ORDER_DEADLINE);
        String lastFailure;
        while (true) {
            try {
                HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 202) {
                    return UUID.fromString(JSON.readTree(response.body()).path("orderId").asString());
                }
                if (response.statusCode() < 500) {
                    throw new AssertionError("POST /orders for " + buyerId + " answered " + response.statusCode()
                            + ": " + response.body());
                }
                lastFailure = "status " + response.statusCode();
            } catch (IOException e) {
                lastFailure = e.toString();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while placing an order for " + buyerId, e);
            }
            if (Instant.now().isAfter(giveUp)) {
                throw new AssertionError("Order for " + buyerId + " was not accepted within "
                        + PLACE_ORDER_DEADLINE + ", last failure: " + lastFailure);
            }
            sleep(RETRY_PAUSE);
        }
    }

    /** Asks to pay, retrying the same request while the Order service is unreachable. */
    static JsonNode pay(UUID orderId, String buyerId, String paymentMethod) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(Stack.ORDER + "/orders/" + orderId + "/pay"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("X-Buyer-Id", buyerId)
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("paymentMethod", paymentMethod))))
                .build();
        Instant giveUp = Instant.now().plus(PLACE_ORDER_DEADLINE);
        while (true) {
            try {
                HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 202) {
                    return JSON.readTree(response.body());
                }
                if (response.statusCode() < 500) {
                    throw new AssertionError("POST /orders/" + orderId + "/pay answered " + response.statusCode()
                            + ": " + response.body());
                }
            } catch (IOException e) {
                // The service may be down on purpose; try again.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while paying " + orderId, e);
            }
            if (Instant.now().isAfter(giveUp)) {
                throw new AssertionError("Payment of " + orderId + " was not accepted within " + PLACE_ORDER_DEADLINE);
            }
            sleep(RETRY_PAUSE);
        }
    }

    /** Every charge the fake bank recorded, by idempotency key (the order id), mapped to its status. */
    static Map<String, String> bankCharges() {
        JsonNode charges = send(HttpRequest.newBuilder(URI.create(Stack.BANK + "/admin/charges"))
                .timeout(Duration.ofSeconds(10)).GET().build(), 200);
        Map<String, String> byKey = new java.util.HashMap<>();
        for (JsonNode charge : charges) {
            byKey.put(charge.path("idempotencyKey").asString(), charge.path("status").asString());
        }
        return byKey;
    }

    static void bankMode(String mode) {
        send(HttpRequest.newBuilder(URI.create(Stack.BANK + "/admin/mode"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("mode", mode)))).build(), 200);
    }

    static JsonNode getOrder(UUID orderId, String buyerId) {
        return get(Stack.ORDER + "/orders/" + orderId, buyerId);
    }

    static void awaitOrderStatus(UUID orderId, String buyerId, String status, Duration timeout) {
        await().atMost(timeout).pollInterval(Duration.ofMillis(500))
                .until(() -> status.equals(getOrder(orderId, buyerId).path("status").asString()));
    }

    static int availableTickets(UUID eventId, UUID categoryId) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(Stack.INVENTORY + "/events/" + eventId + "/categories"))
                .timeout(Duration.ofSeconds(10)).GET().build();
        JsonNode categories = send(request, 200);
        for (JsonNode category : categories) {
            if (categoryId.toString().equals(category.path("id").asString())) {
                return category.path("available").asInt();
            }
        }
        throw new AssertionError("Category " + categoryId + " not listed for event " + eventId);
    }

    private static JsonNode get(String url, String buyerId) {
        return send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                .header("X-Buyer-Id", buyerId).GET().build(), 200);
    }

    private static JsonNode post(String url, Object body, int expectedStatus) {
        return send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(), expectedStatus);
    }

    private static JsonNode send(HttpRequest request, int expectedStatus) {
        try {
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != expectedStatus) {
                throw new AssertionError(request.method() + " " + request.uri() + " answered "
                        + response.statusCode() + ": " + response.body());
            }
            return JSON.readTree(response.body());
        } catch (IOException e) {
            throw new AssertionError(request.method() + " " + request.uri() + " failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted during " + request.method() + " " + request.uri(), e);
        }
    }

    private static void sleep(Duration pause) {
        try {
            Thread.sleep(pause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting to retry", e);
        }
    }
}
