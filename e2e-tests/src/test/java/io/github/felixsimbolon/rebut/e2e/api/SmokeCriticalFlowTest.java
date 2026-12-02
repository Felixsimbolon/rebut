package io.github.felixsimbolon.rebut.e2e.api;

import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.http.ContentType;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The purchase that must never break: an event with a category, an order through the gateway, paid with the approved card. */
@Tag("system")
@Tag("smoke")
class SmokeCriticalFlowTest {

    @Test
    void orderIsHeldPaidAndConfirmed() {
        String eventId = Rest.inventory().contentType(ContentType.JSON).body(Map.of("name", "smoke-" + UUID.randomUUID()))
                .post("/admin/events").then().statusCode(201).extract().path("id");
        String categoryId = Rest.inventory().contentType(ContentType.JSON)
                .body(Map.of("name", "general", "total", 10, "price", 150_000))
                .post("/admin/events/{id}/categories", eventId).then().statusCode(201).extract().path("id");

        String buyer = Rest.newBuyer();
        UUID orderId = Rest.acceptedOrder(buyer, UUID.fromString(categoryId), 2);
        Rest.awaitStatus(buyer, orderId, "HELD");
        assertThat((Integer) Rest.order(buyer, orderId).path("amount")).isEqualTo(300_000);

        Rest.pay(buyer, orderId, "tok_ok").then().statusCode(202).body("orderId", org.hamcrest.Matchers.equalTo(orderId.toString()));
        Rest.awaitStatus(buyer, orderId, "CONFIRMED");
    }
}
