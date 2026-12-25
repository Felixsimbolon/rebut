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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Buyer calls go through the gateway with a token signed for that buyer; admin and bank calls go straight to the
 * service.
 */
final class Api {

    static final JsonMapper JSON = JsonMapper.builder().build();

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private static final Duration PLACE_ORDER_DEADLINE = Duration.ofSeconds(120);
    private static final Duration RETRY_PAUSE = Duration.ofMillis(500);
    private static final Pattern CIRCUIT_STATE = Pattern.compile(
            "resilience4j_circuitbreaker_state\\{.*name=\"bank\".*state=\"([a-z_]+)\".*} (\\S+)");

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

    /**
     * One answer of a queue call. The gateway leaves out what does not apply, so {@code position}, {@code token} and
     * {@code retryAfter} can be null, and {@code pollAfterSeconds} is 0 unless the buyer is WAITING or in the LOBBY.
     */
    record QueueView(int httpStatus, String status, Long position, long pollAfterSeconds, String token, Long retryAfter,
            String drawCommitment) {

        boolean unavailable() {
            return httpStatus == 503;
        }

        /** Seconds to wait before asking again: the server's Retry-After on a 503, else pollAfterSeconds, at least 1. */
        long waitSeconds() {
            return Math.max(1, unavailable() && retryAfter != null ? retryAfter : pollAfterSeconds);
        }
    }

    private Api() {
    }

    static HttpClient http() {
        return HTTP;
    }

    /** Opens the room through the management port, which the e2e override publishes; no docker exec needed. */
    static void openRoom(UUID eventId, int rate, Duration tokenWindow, Duration abandonAfter) {
        openRoom(eventId, Map.of("rate", rate, "tokenWindow", tokenWindow.toSeconds() + "s",
                "abandonAfter", abandonAfter.toSeconds() + "s"));
    }

    /** Opens the room, or changes an open one, with any of the management port's settings. */
    static void openRoom(UUID eventId, Map<String, Object> settings) {
        String body = JSON.writeValueAsString(settings);
        send(HttpRequest.newBuilder(URI.create(roomUrl(eventId))).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), 200);
    }

    /** Closes the room; closing one that is already closed is fine, so a test can call this from a finally block. */
    static void closeRoom(UUID eventId) {
        try {
            Answer answer = exchange(HttpRequest.newBuilder(URI.create(roomUrl(eventId))).timeout(Duration.ofSeconds(10))
                    .DELETE().build());
            if (answer.status() != 200 && answer.status() != 404) {
                throw new AssertionError("DELETE " + roomUrl(eventId) + " answered " + answer.status() + ": " + answer.body());
            }
        } catch (IOException e) {
            throw new AssertionError("Could not close the room of event " + eventId, e);
        }
    }

    /** The admin status of the room: the HTTP status and the JSON body. */
    static Answer roomStatus(UUID eventId) {
        try {
            return exchange(HttpRequest.newBuilder(URI.create(roomUrl(eventId))).timeout(Duration.ofSeconds(10)).GET().build());
        } catch (IOException e) {
            throw new AssertionError("Could not read the room of event " + eventId, e);
        }
    }

    static QueueView join(UUID eventId, String buyerId) {
        return queueCall(asBuyer(buyerId, Stack.GATEWAY + "/events/" + eventId + "/queue")
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.noBody()).build());
    }

    static QueueView queueStatus(UUID eventId, String buyerId) {
        return queueCall(asBuyer(buyerId, Stack.GATEWAY + "/events/" + eventId + "/queue/me")
                .timeout(Duration.ofSeconds(10)).GET().build());
    }

    /** The public record of an event's lottery, asked for as anyone could: without saying who is asking. */
    static Answer draw(UUID eventId) {
        return readDraw(eventId, HttpRequest.newBuilder(URI.create(drawUrl(eventId))));
    }

    /** The same record asked for with a buyer's token, which marks their own entry. */
    static Answer drawAs(UUID eventId, String buyerId) {
        return readDraw(eventId, asBuyer(buyerId, drawUrl(eventId)));
    }

    private static String drawUrl(UUID eventId) {
        return Stack.GATEWAY + "/events/" + eventId + "/queue/draw";
    }

    private static Answer readDraw(UUID eventId, HttpRequest.Builder request) {
        try {
            return exchange(request.timeout(Duration.ofSeconds(10)).GET().build());
        } catch (IOException e) {
            throw new AssertionError("Could not read the draw of event " + eventId, e);
        }
    }

    /** One POST /orders carrying an admission token (or none, when the token is null), with no retry. */
    static Answer placeOnce(String buyerId, String key, UUID categoryId, int quantity, String admissionToken) throws IOException {
        return exchange(placeRequest(buyerId, key, categoryId, quantity, admissionToken));
    }

    /** Like {@link #placeOrder(String, String, UUID, int)}, with the admission token a roomed event needs. */
    static UUID placeOrder(String buyerId, String key, UUID categoryId, int quantity, String admissionToken) {
        return postUntilAccepted(placeRequest(buyerId, key, categoryId, quantity, admissionToken),
                "POST /orders for " + buyerId).orderId();
    }

    static Category createCategory(int total) {
        JsonNode event = post(Stack.INVENTORY + "/admin/events", Map.of("name", "e2e-" + UUID.randomUUID()), 201);
        UUID eventId = UUID.fromString(event.path("id").asString());
        JsonNode category = post(Stack.INVENTORY + "/admin/events/" + eventId + "/categories",
                Map.of("name", "general", "total", total, "price", 150_000), 201);
        return new Category(eventId, UUID.fromString(category.path("id").asString()));
    }

    /** A category of numbered seats, {@code rows} rows of {@code seatsPerRow}, in a new event. */
    static Category createReservedCategory(int rows, int seatsPerRow) {
        JsonNode event = post(Stack.INVENTORY + "/admin/events", Map.of("name", "e2e-" + UUID.randomUUID()), 201);
        UUID eventId = UUID.fromString(event.path("id").asString());
        JsonNode category = post(Stack.INVENTORY + "/admin/events/" + eventId + "/categories",
                Map.of("name", "numbered", "price", 150_000, "layout", Map.of("rows", rows, "seatsPerRow", seatsPerRow)),
                201);
        return new Category(eventId, UUID.fromString(category.path("id").asString()));
    }

    /** The seat map as the store reads it through the gateway: every seat with id, row, number, label and status. */
    static JsonNode seatMap(Category category) {
        return getHonouringLimit(Stack.GATEWAY + "/events/" + category.eventId() + "/categories/"
                + category.categoryId() + "/seats", "reader-" + UUID.randomUUID());
    }

    /** An order for these seats, retried like {@link #placeOrder(String, String, UUID, int)}. */
    static UUID placeSeats(String buyerId, String key, UUID categoryId, List<UUID> seatIds) {
        return postUntilAccepted(orderRequest(buyerId, key, Map.of("categoryId", categoryId, "seatIds", seatIds), null),
                "POST /orders for " + buyerId).orderId();
    }

    /** An order for the best free seats, side by side in one row. */
    static UUID placeBest(String buyerId, String key, UUID categoryId, int quantity) {
        return postUntilAccepted(orderRequest(buyerId, key,
                Map.of("categoryId", categoryId, "quantity", quantity, "bestAvailable", true), null),
                "POST /orders for " + buyerId).orderId();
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
        return JSON.readTree(postUntilAccepted(payRequest(orderId, buyerId, paymentMethod),
                "POST /orders/" + orderId + "/pay").body());
    }

    /** Like {@link #placeOrder(String, String, UUID, int)}, with a W3C traceparent header, so the order joins that trace. */
    static UUID placeOrderInTrace(String buyerId, String key, UUID categoryId, int quantity, String traceparent) {
        return postUntilAccepted(withTraceparent(placeRequest(buyerId, key, categoryId, quantity), traceparent),
                "POST /orders for " + buyerId).orderId();
    }

    /** Like {@link #pay(UUID, String, String)}, with a W3C traceparent header. */
    static JsonNode payInTrace(UUID orderId, String buyerId, String paymentMethod, String traceparent) {
        return JSON.readTree(postUntilAccepted(withTraceparent(payRequest(orderId, buyerId, paymentMethod), traceparent),
                "POST /orders/" + orderId + "/pay").body());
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

    /** A buyer's tickets. */
    static JsonNode tickets(String buyerId) {
        return getHonouringLimit(Stack.GATEWAY + "/tickets", buyerId);
    }

    static JsonNode resale(UUID resaleId, String buyerId) {
        return getHonouringLimit(Stack.GATEWAY + "/resales/" + resaleId, buyerId);
    }

    /** What is on resale for an event, read the way anyone could. */
    static JsonNode listings(UUID eventId) {
        return getHonouringLimit(Stack.GATEWAY + "/events/" + eventId + "/listings", "reader-" + UUID.randomUUID());
    }

    /**
     * One ticket or resale call that changes something, waiting out a 429 and nothing else, so a test can look at a
     * refusal. {@code body} may be null and {@code idempotencyKey} too.
     */
    static Answer write(String buyerId, String path, Object body, String idempotencyKey) {
        HttpRequest.Builder request = asBuyer(buyerId, Stack.GATEWAY + path).timeout(Duration.ofSeconds(10));
        if (body == null) {
            request.POST(HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        }
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        HttpRequest built = request.build();
        Instant giveUp = Instant.now().plus(PLACE_ORDER_DEADLINE);
        try {
            Answer answer = exchange(built);
            while (answer.status() == 429 && Instant.now().isBefore(giveUp)) {
                sleep(answer.waitBeforeRetry());
                answer = exchange(built);
            }
            return answer;
        } catch (IOException e) {
            throw new AssertionError("POST " + path + " failed", e);
        }
    }

    /** Every payout the fake bank made, by idempotency key (the resale purchase id). */
    static Map<String, JsonNode> bankPayouts() {
        JsonNode payouts = send(HttpRequest.newBuilder(URI.create(Stack.BANK + "/admin/payouts"))
                .timeout(Duration.ofSeconds(10)).GET().build(), 200);
        Map<String, JsonNode> byKey = new java.util.HashMap<>();
        for (JsonNode payout : payouts) {
            byKey.put(payout.path("idempotencyKey").asString(), payout);
        }
        return byKey;
    }

    static JsonNode getOrder(UUID orderId, String buyerId) {
        return getHonouringLimit(Stack.GATEWAY + "/orders/" + orderId, buyerId);
    }

    /** The event list the store shows, newest first. A new buyer id per call, so polling cannot use up an allowance. */
    static JsonNode listEvents() {
        return getHonouringLimit(Stack.GATEWAY + "/events", "reader-" + UUID.randomUUID());
    }

    /** One event with its details, as the store's event page reads it through the gateway. */
    static JsonNode readEvent(UUID eventId) {
        return getHonouringLimit(Stack.GATEWAY + "/events/" + eventId, "reader-" + UUID.randomUUID());
    }

    /** One GET of an event with no retry, so a test can look at a 404. */
    static Answer readEventOnce(UUID eventId) throws IOException {
        return exchange(asBuyer("reader-" + UUID.randomUUID(), Stack.GATEWAY + "/events/" + eventId)
                .timeout(Duration.ofSeconds(10)).GET().build());
    }

    /** POST of an event with its details straight to Inventory, which is where /admin lives. */
    static UUID createEvent(Map<String, Object> fields) {
        return UUID.fromString(post(Stack.INVENTORY + "/admin/events", fields, 201).path("id").asString());
    }

    /** PATCH of an event straight to Inventory. A raw string, so a test can send a null to clear a field. */
    static Answer editEvent(UUID eventId, String json) throws IOException {
        return exchange(HttpRequest.newBuilder(URI.create(Stack.INVENTORY + "/admin/events/" + eventId))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(json)).build());
    }

    /** The buyer's own orders, newest first. */
    static JsonNode listOrders(String buyerId) {
        return getHonouringLimit(Stack.GATEWAY + "/orders", buyerId);
    }

    /** PATCH of a category straight to Inventory, which is where /admin lives. One call, so a test can look at a 409. */
    static Answer editCategory(UUID categoryId, Map<String, Object> changes) throws IOException {
        return exchange(HttpRequest.newBuilder(URI.create(Stack.INVENTORY + "/admin/categories/" + categoryId))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(changes))).build());
    }

    /** One GET of a payment code through the gateway with no retry. Needs no token; the name only picks an address. */
    static Answer lookupPaymentCode(String code, String anyName) throws IOException {
        return exchange(HttpRequest.newBuilder(URI.create(Stack.GATEWAY + "/payments/" + code))
                .timeout(Duration.ofSeconds(10))
                .header("X-Forwarded-For", TestTokens.address(anyName)).GET().build());
    }

    /** One pay by code through the gateway with no retry, so a test can look at a 410. */
    static Answer payByCodeOnce(String code, String anyName, String key, String card) throws IOException {
        return exchange(HttpRequest.newBuilder(URI.create(Stack.GATEWAY + "/payments/" + code + "/pay"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("X-Forwarded-For", TestTokens.address(anyName))
                .header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("card", card)))).build());
    }

    /** One cancel through the gateway with no retry, so a test can look at a 409 or a 404. */
    static Answer cancelOrder(UUID orderId, String buyerId) throws IOException {
        return exchange(asBuyer(buyerId, Stack.GATEWAY + "/orders/" + orderId + "/cancel")
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.noBody()).build());
    }

    /** One GET of an order with no retry, so a test can look at a 429. */
    static Answer getOrderOnce(UUID orderId, String buyerId) throws IOException {
        return exchange(asBuyer(buyerId, Stack.GATEWAY + "/orders/" + orderId)
                .timeout(Duration.ofSeconds(10)).GET().build());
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
        return metric(Stack.GATEWAY_MANAGEMENT, metric);
    }

    /**
     * The sum of the samples with this name in one instance's /actuator/prometheus whose labels contain every fragment,
     * such as {@code outcome="published"}; 0 if there are none.
     */
    static double metric(String baseUrl, String name, String... labelFragments) {
        double sum = 0;
        for (String line : scrape(baseUrl, baseUrl)) {
            if ((line.startsWith(name + "{") || line.startsWith(name + " "))
                    && Arrays.stream(labelFragments).allMatch(line::contains)) {
                sum += Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1));
            }
        }
        return sum;
    }

    /**
     * One POST straight to an Order instance, past the gateway, naming the buyer in X-Buyer-Id as the gateway would.
     * For a test that has to choose the instance. {@code body} may be null and {@code idempotencyKey} too.
     */
    static Answer writeToOrder(String orderUrl, String buyerId, String path, Object body, String idempotencyKey) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(orderUrl + path)).timeout(Duration.ofSeconds(10))
                .header("X-Buyer-Id", buyerId);
        if (body == null) {
            request.POST(HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        }
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        try {
            return exchange(request.build());
        } catch (IOException e) {
            throw new AssertionError("POST " + orderUrl + path + " failed", e);
        }
    }

    /**
     * The state of Payment's bank circuit breaker as its metrics show it: "closed", "open", "half_open" and so on.
     * Resilience4j publishes one sample per state and sets the current one to 1.
     */
    static String bankCircuitState() {
        for (String line : scrape(Stack.PAYMENT, "Payment")) {
            Matcher sample = CIRCUIT_STATE.matcher(line);
            if (sample.matches() && Double.parseDouble(sample.group(2)) == 1) {
                return sample.group(1);
            }
        }
        throw new AssertionError("Payment's metrics show no state for the bank circuit breaker");
    }

    private static List<String> scrape(String baseUrl, String service) {
        try {
            HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(baseUrl + "/actuator/prometheus"))
                    .timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
            return response.body().lines().toList();
        } catch (IOException e) {
            throw new AssertionError("Could not read the metrics of " + service, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while reading the metrics of " + service, e);
        }
    }

    private static HttpRequest payRequest(UUID orderId, String buyerId, String paymentMethod) {
        return asBuyer(buyerId, Stack.GATEWAY + "/orders/" + orderId + "/pay")
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("paymentMethod", paymentMethod))))
                .build();
    }

    private static HttpRequest withTraceparent(HttpRequest request, String traceparent) {
        return HttpRequest.newBuilder(request, (name, value) -> true).header("traceparent", traceparent).build();
    }

    private static HttpRequest placeRequest(String buyerId, String key, UUID categoryId, int quantity) {
        return placeRequest(buyerId, key, categoryId, quantity, null);
    }

    private static HttpRequest placeRequest(String buyerId, String key, UUID categoryId, int quantity, String admissionToken) {
        return orderRequest(buyerId, key, Map.of("categoryId", categoryId, "quantity", quantity), admissionToken);
    }

    private static HttpRequest orderRequest(String buyerId, String key, Map<String, Object> order, String admissionToken) {
        String body = JSON.writeValueAsString(order);
        HttpRequest.Builder request = asBuyer(buyerId, Stack.GATEWAY + "/orders")
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (admissionToken != null) {
            request.header("X-Admission-Token", admissionToken);
        }
        return request.build();
    }

    private static String roomUrl(UUID eventId) {
        return Stack.GATEWAY_MANAGEMENT + "/actuator/waitingroom/" + eventId;
    }

    private static QueueView queueCall(HttpRequest request) {
        try {
            Answer answer = exchange(request);
            if (answer.status() != 200 && answer.status() != 503) {
                throw new AssertionError(request.method() + " " + request.uri() + " answered " + answer.status()
                        + ": " + answer.body());
            }
            if (answer.status() == 503) {
                return new QueueView(503, "UNAVAILABLE", null, 0, null, answer.retryAfter(), null);
            }
            JsonNode view = JSON.readTree(answer.body());
            return new QueueView(200, view.path("status").asString(),
                    view.has("position") ? view.path("position").asLong() : null,
                    view.path("pollAfterSeconds").asLong(0),
                    view.has("admissionToken") ? view.path("admissionToken").asString() : null, null,
                    view.has("drawCommitment") ? view.path("drawCommitment").asString() : null);
        } catch (IOException e) {
            throw new AssertionError(request.method() + " " + request.uri() + " failed", e);
        }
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

    /** A request for a buyer's own route or a public one; public routes ignore the token. */
    private static HttpRequest.Builder asBuyer(String buyerId, String url) {
        return HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + TestTokens.forBuyer(buyerId))
                .header("X-Forwarded-For", TestTokens.address(buyerId));
    }

    private static JsonNode getHonouringLimit(String url, String buyerId) {
        HttpRequest request = asBuyer(buyerId, url).timeout(Duration.ofSeconds(10)).GET().build();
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
