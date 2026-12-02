package io.github.felixsimbolon.rebut.e2e.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.Duration;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What POST /orders refuses. The limit on tickets per order is read from the order service's own settings. Every
 * request uses a new buyer, so the gateway's write limit never answers 429 in place of the validation under test.
 */
@Tag("system")
class OrderValidationTest {

    private static Rest.Category category;
    private static int max;

    @BeforeAll
    static void aCategoryWithRoomForEveryCase() {
        category = Rest.createCategory(1000);
        max = Rest.maxTicketsPerOrder();
    }

    private static String body(String quantity) {
        return "{\"categoryId\":\"" + category.categoryId() + "\",\"quantity\":" + quantity + "}";
    }

    @ParameterizedTest(name = "quantity {0} is refused with 400")
    @ValueSource(strings = {"0", "-1", "-2147483648", "2147483647"})
    void quantityOutsideTheLimitsIsRefused(String quantity) {
        Rest.placeRaw(Rest.newBuyer(), Rest.newKey(), body(quantity)).then().statusCode(400);
    }

    @Test
    void exactlyTheMaximumIsAccepted() {
        Rest.placeRaw(Rest.newBuyer(), Rest.newKey(), body(Integer.toString(max))).then().statusCode(202);
    }

    @Test
    void oneAboveTheMaximumIsRefusedAndNamesTheLimit() {
        Rest.placeRaw(Rest.newBuyer(), Rest.newKey(), body(Integer.toString(max + 1))).then().statusCode(400)
                .body("detail", containsString("between 1 and " + max));
    }

    @Test
    void theSmallestValidQuantityIsAccepted() {
        Rest.placeRaw(Rest.newBuyer(), Rest.newKey(), body("1")).then().statusCode(202);
    }

    static Stream<Arguments> badBodies() {
        return Stream.of(
                Arguments.of("empty object", "{}"),
                Arguments.of("no body at all", ""),
                Arguments.of("quantity left out", "{\"categoryId\":\"" + UUID.randomUUID() + "\"}"),
                Arguments.of("categoryId left out", "{\"quantity\":1}"),
                Arguments.of("categoryId null", "{\"categoryId\":null,\"quantity\":1}"),
                Arguments.of("categoryId not a UUID", "{\"categoryId\":\"not-a-uuid\",\"quantity\":1}"),
                Arguments.of("quantity is text", "{\"categoryId\":\"" + UUID.randomUUID() + "\",\"quantity\":\"abc\"}"),
                Arguments.of("quantity too big for an int", "{\"categoryId\":\"" + UUID.randomUUID() + "\",\"quantity\":99999999999}"),
                Arguments.of("truncated JSON", "{\"categoryId\":"),
                Arguments.of("not JSON", "quantity=1"),
                Arguments.of("JSON array", "[]"),
                Arguments.of("email without an at sign", "{\"categoryId\":\"" + UUID.randomUUID() + "\",\"quantity\":1,\"email\":\"nobody\"}"),
                Arguments.of("email with spaces", "{\"categoryId\":\"" + UUID.randomUUID() + "\",\"quantity\":1,\"email\":\"a b@example.com\"}"),
                Arguments.of("email over 254 characters", "{\"categoryId\":\"" + UUID.randomUUID() + "\",\"quantity\":1,\"email\":\""
                        + "a".repeat(250) + "@x.io\"}"));
    }

    @ParameterizedTest(name = "{0} is refused with 400")
    @MethodSource("badBodies")
    void malformedOrMissingFieldsAreRefused(String name, String body) {
        Rest.placeRaw(Rest.newBuyer(), Rest.newKey(), body).then().statusCode(400);
    }

    @Test
    void anEmailOfExactly254CharactersIsAccepted() {
        String local = "a".repeat(254 - "@x.io".length());
        String body = "{\"categoryId\":\"" + category.categoryId() + "\",\"quantity\":1,\"email\":\"" + local + "@x.io\"}";

        Rest.placeRaw(Rest.newBuyer(), Rest.newKey(), body).then().statusCode(202);
    }

    @Test
    void aMissingIdempotencyKeyIsRefused() {
        Rest.placeRaw(Rest.newBuyer(), null, body("1")).then().statusCode(400);
    }

    @Test
    void aBlankIdempotencyKeyIsRefused() {
        Rest.placeRaw(Rest.newBuyer(), "   ", body("1")).then().statusCode(400);
    }

    @Test
    void aBodyThatIsNotJsonContentTypeIsRefusedWith415() {
        Rest.gatewayAs(Rest.newBuyer()).header(Rest.KEY, Rest.newKey()).contentType(ContentType.TEXT)
                .body(body("1")).post("/orders").then().statusCode(415);
    }

    @Test
    void anUnknownCategoryIsAcceptedFirstThenTheOrderFailsWithAReason() {
        String buyer = Rest.newBuyer();
        UUID orderId = Rest.acceptedOrder(buyer, UUID.randomUUID(), 1);

        await().atMost(Duration.ofSeconds(45)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
            Response order = Rest.order(buyer, orderId);
            assertThat((String) order.path("status")).isEqualTo("FAILED");
            assertThat((String) order.path("failureReason")).isNotBlank();
        });
    }

    @Test
    void payWithoutAPaymentMethodIsRefused() {
        Rest.Held held = Rest.heldOrder(1);

        Rest.gatewayAs(held.buyer()).contentType(ContentType.JSON).body("{}")
                .post("/orders/{id}/pay", held.orderId()).then().statusCode(400);
    }

    @Test
    void payWithABlankPaymentMethodIsRefused() {
        Rest.Held held = Rest.heldOrder(1);

        Rest.gatewayAs(held.buyer()).contentType(ContentType.JSON).body("{\"paymentMethod\":\"  \"}")
                .post("/orders/{id}/pay", held.orderId()).then().statusCode(400);
    }

    @Test
    void payWithMalformedJsonIsRefused() {
        Rest.Held held = Rest.heldOrder(1);

        Rest.gatewayAs(held.buyer()).contentType(ContentType.JSON).body("{\"paymentMethod\":")
                .post("/orders/{id}/pay", held.orderId()).then().statusCode(400);
    }

    @Test
    void anOrderIdThatIsNotAUuidIsRefused() {
        Rest.gatewayAs(Rest.newBuyer()).get("/orders/{id}", "not-a-uuid").then().statusCode(400);
        Rest.gatewayAs(Rest.newBuyer()).post("/orders/{id}/cancel", "not-a-uuid").then().statusCode(400);
    }

    @Test
    void payByCodeNeedsAnIdempotencyKeyAndACard() {
        Rest.Held held = Rest.heldOrder(1);

        Rest.payByCode(held.paymentCode(), null, "tok_ok").then().statusCode(400);
        Rest.gatewayAs("pay-" + UUID.randomUUID()).header(Rest.KEY, Rest.newKey()).contentType(ContentType.JSON)
                .body("{}").post("/payments/{code}/pay", held.paymentCode()).then().statusCode(400);
    }
}
