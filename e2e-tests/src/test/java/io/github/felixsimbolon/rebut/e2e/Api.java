package io.github.felixsimbolon.rebut.e2e;

import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Buyer calls go through the gateway; admin and bank calls go straight to the service. */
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

    /** One reply from the gateway. {@code retryAfter} is the Retry-After header in seconds, null when absent. */
    record Answer(int status, String body, Long retryAfter) {

        UUID orderId() {
            return UUID.fromString(JSON.readTree(body).path("orderId").asString());
        }

        /** How long to wait before asking again: the server's Retry-After plus a margin for clock rounding. */
        Duration waitBeforeRetry() {
            return Duration.ofSeconds(retryAfter == null ? 1 : retryAfter).plusMillis(250);
        }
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

    /** One POST /orders with no retry, so a test can look at a 429. */
    static Answer placeOnce(String buyerId, String key, UUID categoryId, int quantity) throws IOException {
        return exchange(placeRequest(buyerId, key, categoryId, quantity));
    }

    /**
     * Sends the same buyer, key and body until the order is accepted, because a service may be down on purpose
     * and the gateway may ask the buyer to wait. Repeating is safe only because the key makes the order idempotent.
     */
    static UUID placeOrder(String buyerId, String key, UUID categoryId, int quantity) {
        return postUntilAccepted(placeRequest(buyerId, key, categoryId, quantity), "POST /orders for " + buyerId)
                .orderId();
    }

    /** Asks to pay, retrying the same request while the Order service is unreachable or the buyer is limited. */
    static JsonNode pay(UUID orderId, String buyerId, String paymentMethod) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(Stack.GATEWAY + "/orders/" + orderId + "/pay"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("X-Buyer-Id", buyerId)
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("paymentMethod", paymentMethod))))
                .build();
        return JSON.readTree(postUntilAccepted(request, "POST /orders/" + orderId + "/pay").body());
    }

    /** All requests sent at once from separate threads, each with its own key; the answers in no particular order. */
    static List<Answer> burst(String buyerId, UUID categoryId, int requests) {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Answer>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < requests; i++) {
                String key = "burst-" + UUID.randomUUID();
                futures.add(pool.submit(() -> {
                    start.await();
                    return placeOnce(buyerId, key, categoryId, 1);
                }));
            }
            start.countDown();
            List<Answer> answers = new ArrayList<>();
            for (Future<Answer> future : futures) {
                answers.add(future.get());
            }
            return answers;
        } catch (ExecutionException e) {
            throw new AssertionError("A burst request failed for " + buyerId, e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted during a burst for " + buyerId, e);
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
        return getHonouringLimit(Stack.GATEWAY + "/orders/" + orderId, buyerId);
    }

    /** One GET of an order with no retry, so a test can look at a 429. */
    static Answer getOrderOnce(UUID orderId, String buyerId) throws IOException {
        return exchange(HttpRequest.newBuilder(URI.create(Stack.GATEWAY + "/orders/" + orderId))
                .timeout(Duration.ofSeconds(10)).header("X-Buyer-Id", buyerId).GET().build());
    }

    static void awaitOrderStatus(UUID orderId, String buyerId, String status, Duration timeout) {
        await().atMost(timeout).pollInterval(Duration.ofMillis(500))
                .until(() -> status.equals(getOrder(orderId, buyerId).path("status").asString()));
    }

    static int availableTickets(UUID eventId, UUID categoryId) {
        // A new buyer id per call, so polling the count cannot use up one buyer's allowance.
        JsonNode categories = getHonouringLimit(Stack.GATEWAY + "/events/" + eventId + "/categories",
                "reader-" + UUID.randomUUID());
        for (JsonNode category : categories) {
            if (categoryId.toString().equals(category.path("id").asString())) {
                return category.path("available").asInt();
            }
        }
        throw new AssertionError("Category " + categoryId + " not listed for event " + eventId);
    }

    /** The sum of a counter's samples in the gateway's own metrics, 0 if none exist yet. */
    static double gatewayCounter(String metric) {
        try {
            HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(Stack.GATEWAY_MANAGEMENT + "/actuator/prometheus"))
                    .timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
            double sum = 0;
            for (String line : response.body().split("\n")) {
                if (line.startsWith(metric + "{") || line.startsWith(metric + " ")) {
                    sum += Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1));
                }
            }
            return sum;
        } catch (IOException e) {
            throw new AssertionError("Could not read the gateway's metrics", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while reading the gateway's metrics", e);
        }
    }

    private static HttpRequest placeRequest(String buyerId, String key, UUID categoryId, int quantity) {
        String body = JSON.writeValueAsString(Map.of("categoryId", categoryId, "quantity", quantity));
        return HttpRequest.newBuilder(URI.create(Stack.GATEWAY + "/orders"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("X-Buyer-Id", buyerId)
                .header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
    }

    /** A 429 is waited out for as long as the gateway says; a 5xx or a dropped connection is retried soon. */
    private static Answer postUntilAccepted(HttpRequest request, String what) {
        Instant giveUp = Instant.now().plus(PLACE_ORDER_DEADLINE);
        String lastFailure;
        while (true) {
            Duration pause = RETRY_PAUSE;
            try {
                Answer answer = exchange(request);
                if (answer.status() == 202) {
                    return answer;
                }
                if (answer.status() == 429) {
                    pause = answer.waitBeforeRetry();
                    lastFailure = "status 429";
                } else if (answer.status() < 500) {
                    throw new AssertionError(what + " answered " + answer.status() + ": " + answer.body());
                } else {
                    lastFailure = "status " + answer.status();
                }
            } catch (IOException e) {
                lastFailure = e.toString();
            }
            if (Instant.now().isAfter(giveUp)) {
                throw new AssertionError(what + " was not accepted within " + PLACE_ORDER_DEADLINE
                        + ", last failure: " + lastFailure);
            }
            sleep(pause);
        }
    }

    private static JsonNode getHonouringLimit(String url, String buyerId) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                .header("X-Buyer-Id", buyerId).GET().build();
        Instant giveUp = Instant.now().plus(PLACE_ORDER_DEADLINE);
        while (true) {
            try {
                Answer answer = exchange(request);
                if (answer.status() == 200) {
                    return JSON.readTree(answer.body());
                }
                if (answer.status() != 429 || Instant.now().isAfter(giveUp)) {
                    throw new AssertionError("GET " + url + " answered " + answer.status() + ": " + answer.body());
                }
                sleep(answer.waitBeforeRetry());
            } catch (IOException e) {
                throw new AssertionError("GET " + url + " failed", e);
            }
        }
    }

    private static Answer exchange(HttpRequest request) throws IOException {
        try {
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            Long retryAfter = response.headers().firstValue("Retry-After").map(Long::parseLong).orElse(null);
            return new Answer(response.statusCode(), response.body(), retryAfter);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted during " + request.method() + " " + request.uri(), e);
        }
    }

    private static JsonNode post(String url, Object body, int expectedStatus) {
        return send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(), expectedStatus);
    }

    private static JsonNode send(HttpRequest request, int expectedStatus) {
        try {
            Answer answer = exchange(request);
            if (answer.status() != expectedStatus) {
                throw new AssertionError(request.method() + " " + request.uri() + " answered "
                        + answer.status() + ": " + answer.body());
            }
            return JSON.readTree(answer.body());
        } catch (IOException e) {
            throw new AssertionError(request.method() + " " + request.uri() + " failed", e);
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
