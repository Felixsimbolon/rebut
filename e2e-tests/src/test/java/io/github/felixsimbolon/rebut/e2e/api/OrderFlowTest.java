package io.github.felixsimbolon.rebut.e2e.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Each step of buying, read through the gateway the way a buyer's client does. */
@Tag("system")
class OrderFlowTest {

    @Test
    void placeAnswers202WithLocationAndThenTheOrderIsHeldWithAPaymentCode() {
        Rest.Category category = Rest.createCategory(20);
        String buyer = Rest.newBuyer();

        Response placed = Rest.place(buyer, category.categoryId(), 3);
        placed.then().statusCode(202).body("status", equalTo("PENDING")).body("orderId", notNullValue());
        String orderId = placed.path("orderId");
        assertThat(placed.header("Location")).isEqualTo("/orders/" + orderId);

        Rest.awaitStatus(buyer, UUID.fromString(orderId), "HELD");
        Rest.order(buyer, UUID.fromString(orderId)).then().statusCode(200)
                .body("orderId", equalTo(orderId))
                .body("categoryId", equalTo(category.categoryId().toString()))
                .body("quantity", equalTo(3))
                .body("amount", equalTo(450_000))
                .body("holdExpiresAt", notNullValue())
                .body("paymentCode", matchesPattern("[0-9]{16}"))
                .body("paymentExpiresAt", notNullValue());
        assertThat(availableTickets(category)).isEqualTo(17);
    }

    @Test
    void placingTwiceWithTheSameKeyReturnsTheSameOrderAndHoldsOnce() {
        Rest.Category category = Rest.createCategory(20);
        String buyer = Rest.newBuyer();
        String key = Rest.newKey();
        String body = "{\"categoryId\":\"" + category.categoryId() + "\",\"quantity\":2}";

        String first = Rest.placeRaw(buyer, key, body).then().statusCode(202).extract().path("orderId");
        String second = Rest.placeRaw(buyer, key, body).then().statusCode(202).extract().path("orderId");

        assertThat(second).isEqualTo(first);
        Rest.awaitStatus(buyer, UUID.fromString(first), "HELD");
        assertThat(availableTickets(category)).isEqualTo(18);
    }

    @Test
    void reusingAKeyForADifferentOrderIsRefusedWith422() {
        Rest.Category category = Rest.createCategory(20);
        String buyer = Rest.newBuyer();
        String key = Rest.newKey();
        Rest.placeRaw(buyer, key, "{\"categoryId\":\"" + category.categoryId() + "\",\"quantity\":1}")
                .then().statusCode(202);

        Rest.placeRaw(buyer, key, "{\"categoryId\":\"" + category.categoryId() + "\",\"quantity\":2}")
                .then().statusCode(422);
    }

    @Test
    void listShowsOnlyTheBuyersOwnOrdersNewestFirst() {
        Rest.Category category = Rest.createCategory(20);
        String buyer = Rest.newBuyer();
        UUID older = Rest.acceptedOrder(buyer, category.categoryId(), 1);
        UUID newer = Rest.acceptedOrder(buyer, category.categoryId(), 1);
        UUID someoneElses = Rest.acceptedOrder(Rest.newBuyer(), category.categoryId(), 1);

        Response list = Rest.gatewayAs(buyer).get("/orders");
        list.then().statusCode(200);
        List<String> ids = list.path("orderId");
        assertThat(ids).containsExactly(newer.toString(), older.toString());
        assertThat(ids).doesNotContain(someoneElses.toString());
    }

    @Test
    void aBuyerWithNoOrdersGetsAnEmptyList() {
        Rest.gatewayAs(Rest.newBuyer()).get("/orders").then().statusCode(200).body("size()", equalTo(0));
    }

    @Test
    void payingWithTheApprovedCardConfirmsTheOrderAndSellsTheTickets() {
        Rest.Held held = Rest.heldOrder(2);

        Rest.pay(held.buyer(), held.orderId(), "tok_ok").then().statusCode(202)
                .body("orderId", equalTo(held.orderId().toString()))
                .body("status", equalTo("PAYING"));
        Rest.awaitStatus(held.buyer(), held.orderId(), "CONFIRMED");

        Rest.inventory().get("/admin/events/{id}/summary", held.category().eventId()).then().statusCode(200)
                .body("[0].sold", equalTo(2)).body("[0].held", equalTo(0));
    }

    @Test
    void payingWithTheDeclinedCardFailsThePaymentAndFreesTheTickets() {
        Rest.Held held = Rest.heldOrder(2);

        Rest.pay(held.buyer(), held.orderId(), "tok_decline").then().statusCode(202);
        Rest.awaitStatus(held.buyer(), held.orderId(), "PAYMENT_FAILED");

        await().atMost(Duration.ofSeconds(30)).untilAsserted(
                () -> assertThat(availableTickets(held.category())).isEqualTo(50));
    }

    @Test
    void cancellingAHeldOrderCancelsItAndFreesTheTickets() {
        Rest.Held held = Rest.heldOrder(4);
        assertThat(availableTickets(held.category())).isEqualTo(46);

        Rest.cancel(held.buyer(), held.orderId()).then().statusCode(200).body("status", equalTo("CANCELLED"));

        Rest.order(held.buyer(), held.orderId()).then().body("status", equalTo("CANCELLED"));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(
                () -> assertThat(availableTickets(held.category())).isEqualTo(50));
    }

    @Test
    void paymentCodeIsReadableByAnyoneWithoutRevealingTheBuyer() {
        Rest.Held held = Rest.heldOrder(2);

        Rest.gatewayAs("stranger-" + UUID.randomUUID()).get("/payments/{code}", held.paymentCode())
                .then().statusCode(200)
                .body("paymentCode", equalTo(held.paymentCode()))
                .body("orderId", equalTo(held.orderId().toString()))
                .body("status", equalTo("HELD"))
                .body("amount", equalTo(300_000))
                .body("quantity", equalTo(2))
                .body("payable", equalTo(true))
                .body(not(containsString(held.buyer())));
    }

    @Test
    void paymentCodeCanBePaidByAStrangerAndTheBuyersOrderIsConfirmed() {
        Rest.Held held = Rest.heldOrder(1);
        String key = Rest.newKey();

        Rest.payByCode(held.paymentCode(), key, "tok_ok").then().statusCode(202)
                .body("orderId", equalTo(held.orderId().toString()));
        Rest.payByCode(held.paymentCode(), key, "tok_ok").then().statusCode(202);

        Rest.awaitStatus(held.buyer(), held.orderId(), "CONFIRMED");
        Rest.gatewayAs("stranger-" + UUID.randomUUID()).get("/payments/{code}", held.paymentCode())
                .then().statusCode(200).body("payable", equalTo(false));
    }

    @Test
    void eventsAndCategoriesAreReadableThroughTheGateway() {
        Rest.Category category = Rest.createCategory(7);
        String reader = "reader-" + UUID.randomUUID();

        Rest.gatewayAs(reader).get("/events").then().statusCode(200).body("id", hasItem(category.eventId().toString()));
        Rest.gatewayAs(reader).get("/events/{id}", category.eventId()).then().statusCode(200)
                .body("id", equalTo(category.eventId().toString()));
        Rest.gatewayAs(reader).get("/events/{id}/categories", category.eventId()).then().statusCode(200)
                .body("[0].id", equalTo(category.categoryId().toString()))
                .body("[0].total", equalTo(7))
                .body("[0].price", equalTo(150_000))
                .body("[0].name", equalTo("general"));
    }

    @Test
    void theGatewayDoesNotRouteInventoryAdmin() {
        Rest.gatewayAs(Rest.newBuyer()).get("/admin/events").then().statusCode(404);
    }

    @Test
    void locationHeaderOfPayPointsAtTheOrder() {
        Rest.Held held = Rest.heldOrder(1);

        Response paid = Rest.pay(held.buyer(), held.orderId(), "tok_ok");

        paid.then().statusCode(202).header("Location", endsWith("/orders/" + held.orderId()));
    }

    private static int availableTickets(Rest.Category category) {
        return Rest.inventory().get("/admin/categories/{id}/available", category.categoryId())
                .then().statusCode(200).extract().path("available");
    }
}
