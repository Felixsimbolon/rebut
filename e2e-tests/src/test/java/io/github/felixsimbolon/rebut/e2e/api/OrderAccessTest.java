package io.github.felixsimbolon.rebut.e2e.api;

import static io.github.felixsimbolon.rebut.e2e.api.Rest.BUYER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.http.ContentType;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Who may do what. The gateway trusts X-Buyer-Id and has no login, so identity here means the header: without it the
 * gateway refuses, and with another buyer's id the order service answers as if the order did not exist.
 */
@Tag("system")
class OrderAccessTest {

    private static final String UNKNOWN_CODE = "0000000000000000";

    @Test
    void placingWithoutABuyerIdIsRefusedByTheGateway() {
        Rest.Category category = Rest.createCategory(5);

        Rest.gateway().header(Rest.KEY, Rest.newKey()).contentType(ContentType.JSON)
                .body("{\"categoryId\":\"" + category.categoryId() + "\",\"quantity\":1}")
                .post("/orders").then().statusCode(400).body("detail", containsString("X-Buyer-Id"));
    }

    @Test
    void placingWithABlankBuyerIdIsRefusedByTheGateway() {
        Rest.Category category = Rest.createCategory(5);

        Rest.placeRaw("   ", Rest.newKey(), "{\"categoryId\":\"" + category.categoryId() + "\",\"quantity\":1}")
                .then().statusCode(400);
    }

    @Test
    void listingWithoutABuyerIdIsRefusedByTheGateway() {
        Rest.gateway().get("/orders").then().statusCode(400).body("detail", containsString("X-Buyer-Id"));
    }

    @Test
    void everyBuyerFacingRouteNeedsABuyerId() {
        UUID id = UUID.randomUUID();

        Rest.gateway().get("/orders/{id}", id).then().statusCode(400);
        Rest.gateway().post("/orders/{id}/cancel", id).then().statusCode(400);
        Rest.gateway().contentType(ContentType.JSON).body("{\"paymentMethod\":\"tok_ok\"}")
                .post("/orders/{id}/pay", id).then().statusCode(400);
        Rest.gateway().get("/events").then().statusCode(400);
        Rest.gateway().get("/payments/{code}", UNKNOWN_CODE).then().statusCode(400);
    }

    @Test
    void anotherBuyerCannotReadAnOrderAndGetsTheSameAnswerAsForAnUnknownOne() {
        Rest.Held held = Rest.heldOrder(1);
        String mallory = Rest.newBuyer();

        String hers = Rest.order(mallory, held.orderId()).then().statusCode(404).extract().path("detail");
        String unknown = Rest.order(mallory, UUID.randomUUID()).then().statusCode(404).extract().path("detail");

        assertThat(hers).contains("not found").doesNotContain(held.buyer());
        assertThat(unknown).contains("not found");
    }

    @Test
    void anotherBuyerCannotPayAnOrder() {
        Rest.Held held = Rest.heldOrder(1);

        Rest.pay(Rest.newBuyer(), held.orderId(), "tok_ok").then().statusCode(404);

        Rest.order(held.buyer(), held.orderId()).then().body("status", equalTo("HELD"));
    }

    @Test
    void anotherBuyerCannotCancelAnOrder() {
        Rest.Held held = Rest.heldOrder(1);

        Rest.cancel(Rest.newBuyer(), held.orderId()).then().statusCode(404);

        Rest.order(held.buyer(), held.orderId()).then().body("status", equalTo("HELD"));
    }

    @Test
    void anotherBuyersListDoesNotContainTheOrder() {
        Rest.Held held = Rest.heldOrder(1);

        List<String> ids = Rest.gatewayAs(Rest.newBuyer()).get("/orders").then().statusCode(200).extract().path("orderId");

        assertThat(ids).doesNotContain(held.orderId().toString());
    }

    @Test
    void theBuyerIdIsMatchedExactlyNotByPrefixOrCase() {
        Rest.Held held = Rest.heldOrder(1);

        Rest.order(held.buyer().toUpperCase(), held.orderId()).then().statusCode(404);
        Rest.order(held.buyer().substring(0, held.buyer().length() - 1), held.orderId()).then().statusCode(404);
        Rest.gateway().header(BUYER, held.buyer()).get("/orders/{id}", held.orderId()).then().statusCode(200);
    }

    @Test
    void anUnknownOrderIsNotFoundForReadPayAndCancel() {
        String buyer = Rest.newBuyer();
        UUID unknown = UUID.randomUUID();

        Rest.order(buyer, unknown).then().statusCode(404);
        Rest.pay(buyer, unknown, "tok_ok").then().statusCode(404);
        Rest.cancel(buyer, unknown).then().statusCode(404);
    }

    @Test
    void anUnknownEventIsNotFound() {
        String reader = "reader-" + UUID.randomUUID();
        UUID unknown = UUID.randomUUID();

        Rest.gatewayAs(reader).get("/events/{id}", unknown).then().statusCode(404);
        Rest.gatewayAs(reader).get("/events/{id}/categories", unknown).then().statusCode(404);
    }

    @Test
    void anUnknownPaymentCodeIsNotFoundWhetherOrNotItIsWellFormed() {
        Rest.gatewayAs(Rest.newBuyer()).get("/payments/{code}", UNKNOWN_CODE).then().statusCode(404);
        Rest.gatewayAs(Rest.newBuyer()).get("/payments/{code}", "abc").then().statusCode(404);
        Rest.gatewayAs(Rest.newBuyer()).get("/payments/{code}", "12345678901234567").then().statusCode(404);
        Rest.payByCode(UNKNOWN_CODE, Rest.newKey(), "tok_ok").then().statusCode(404);
        Rest.payByCode("abc", Rest.newKey(), "tok_ok").then().statusCode(404);
    }
}
