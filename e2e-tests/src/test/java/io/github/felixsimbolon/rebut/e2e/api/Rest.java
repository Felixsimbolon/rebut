package io.github.felixsimbolon.rebut.e2e.api;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.e2e.Stack;
import io.github.felixsimbolon.rebut.e2e.TestTokens;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/**
 * Request builders and small flows shared by the API tests. Every call that writes through the gateway takes a buyer
 * id, because the gateway's write limit is five requests per buyer and then one per five seconds: a test that needs
 * several writes uses one id per scenario and never reuses it across tests.
 */
final class Rest {

    static final String BUYER = "X-Buyer-Id";
    static final String KEY = "Idempotency-Key";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private Rest() {
    }

    /** Jackson 3 is what the repo uses and REST Assured only maps with Jackson 2, so bodies are serialised here. */
    static String json(Object value) {
        return JSON.writeValueAsString(value);
    }

    static String newBuyer() {
        return "api-" + UUID.randomUUID();
    }

    static String newKey() {
        return UUID.randomUUID().toString();
    }

    static RequestSpecification gateway() {
        return given().baseUri(Stack.GATEWAY).accept(ContentType.JSON);
    }

    /** With a token signed for this buyer, and an address of its own for the routes counted by address. */
    static RequestSpecification gatewayAs(String buyer) {
        return gateway().header("Authorization", "Bearer " + TestTokens.forBuyer(buyer))
                .header("X-Forwarded-For", TestTokens.address(buyer));
    }

    static RequestSpecification inventory() {
        return given().baseUri(Stack.INVENTORY).accept(ContentType.JSON);
    }

    static RequestSpecification demo() {
        return given().baseUri(Stack.DEMO).accept(ContentType.JSON);
    }

    /** The body is a raw string so a test can send JSON that no object would produce. */
    static Response placeRaw(String buyer, String key, String body) {
        RequestSpecification request = gatewayAs(buyer).contentType(ContentType.JSON);
        if (key != null) {
            request.header(KEY, key);
        }
        return request.body(body).post("/orders");
    }

    static Response place(String buyer, UUID categoryId, int quantity) {
        return placeRaw(buyer, newKey(), "{\"categoryId\":\"" + categoryId + "\",\"quantity\":" + quantity + "}");
    }

    static Response pay(String buyer, UUID orderId, String card) {
        return gatewayAs(buyer).contentType(ContentType.JSON).body(json(Map.of("paymentMethod", card)))
                .post("/orders/{id}/pay", orderId);
    }

    static Response cancel(String buyer, UUID orderId) {
        return gatewayAs(buyer).post("/orders/{id}/cancel", orderId);
    }

    static Response order(String buyer, UUID orderId) {
        return gatewayAs(buyer).get("/orders/{id}", orderId);
    }

    static Response payByCode(String code, String key, String card) {
        RequestSpecification request = gatewayAs("pay-" + UUID.randomUUID()).contentType(ContentType.JSON);
        if (key != null) {
            request.header(KEY, key);
        }
        return request.body(json(Map.of("card", card))).post("/payments/{code}/pay", code);
    }

    /** Creates an event and one category through Inventory's admin port, which the gateway does not route. */
    static Category createCategory(int total) {
        String eventId = inventory().contentType(ContentType.JSON).body(json(Map.of("name", "api-" + UUID.randomUUID())))
                .post("/admin/events").then().statusCode(201).extract().path("id");
        String categoryId = inventory().contentType(ContentType.JSON)
                .body(json(Map.of("name", "general", "total", total, "price", 150_000)))
                .post("/admin/events/{id}/categories", eventId).then().statusCode(201).extract().path("id");
        return new Category(UUID.fromString(eventId), UUID.fromString(categoryId));
    }

    /** A category of numbered seats, {@code rows} rows of {@code seatsPerRow}, in a new event. */
    static Category createReservedCategory(int rows, int seatsPerRow) {
        String eventId = inventory().contentType(ContentType.JSON).body(json(Map.of("name", "api-" + UUID.randomUUID())))
                .post("/admin/events").then().statusCode(201).extract().path("id");
        String categoryId = inventory().contentType(ContentType.JSON)
                .body(json(Map.of("name", "numbered", "price", 150_000,
                        "layout", Map.of("rows", rows, "seatsPerRow", seatsPerRow))))
                .post("/admin/events/{id}/categories", eventId).then().statusCode(201).extract().path("id");
        return new Category(UUID.fromString(eventId), UUID.fromString(categoryId));
    }

    record Category(UUID eventId, UUID categoryId) {
    }

    /** Places an order for a fresh buyer and waits until Inventory holds it. */
    static Held heldOrder(int quantity) {
        Category category = createCategory(50);
        String buyer = newBuyer();
        UUID orderId = acceptedOrder(buyer, category.categoryId(), quantity);
        awaitStatus(buyer, orderId, "HELD");
        return new Held(buyer, orderId, category, order(buyer, orderId).path("paymentCode"));
    }

    record Held(String buyer, UUID orderId, Category category, String paymentCode) {
    }

    static UUID acceptedOrder(String buyer, UUID categoryId, int quantity) {
        String id = place(buyer, categoryId, quantity).then().statusCode(202).extract().path("orderId");
        return UUID.fromString(id);
    }

    /** Polls twice a second, under the gateway's read limit of five per second per buyer. */
    static void awaitStatus(String buyer, UUID orderId, String status) {
        awaitStatus(buyer, orderId, status, Duration.ofSeconds(45));
    }

    static void awaitStatus(String buyer, UUID orderId, String status, Duration timeout) {
        await().atMost(timeout).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
            Response response = order(buyer, orderId);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat((String) response.path("status")).isEqualTo(status);
        });
    }

    /** The limit is read from the service's own settings, so the boundary tests follow it when it changes. */
    static int maxTicketsPerOrder() {
        String override = System.getProperty("rebut.maxTicketsPerOrder");
        if (override != null && !override.isBlank()) {
            return Integer.parseInt(override.strip());
        }
        Path file = Path.of("").toAbsolutePath().getParent().resolve("order-service/src/main/resources/application.yml");
        Pattern pattern = Pattern.compile("^\\s*max-tickets-per-order:\\s*(\\d+)\\s*$");
        try {
            for (String line : Files.readAllLines(file)) {
                Matcher matcher = pattern.matcher(line);
                if (matcher.matches()) {
                    return Integer.parseInt(matcher.group(1));
                }
            }
        } catch (IOException e) {
            throw new AssertionError("Could not read " + file, e);
        }
        throw new AssertionError("No max-tickets-per-order in " + file);
    }
}
