package io.github.felixsimbolon.rebut.e2e.api;

import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The request shapes of numbered seats and the public seat map, read through the gateway. */
@Tag("system")
class ReservedSeatingApiTest {

    @Test
    void theSeatMapIsPublicAndListsEverySeatRowByRow() {
        Rest.Category category = Rest.createReservedCategory(2, 3);

        Rest.gateway().get("/events/{event}/categories/{category}/seats", category.eventId(), category.categoryId())
                .then().statusCode(200)
                .body("", hasSize(6))
                .body("label", contains("A1", "A2", "A3", "B1", "B2", "B3"))
                .body("status", everyItem(equalTo("AVAILABLE")));
    }

    @Test
    void aGeneralCategoryHasNoSeatMap() {
        Rest.Category category = Rest.createCategory(10);

        Rest.gateway().get("/events/{event}/categories/{category}/seats", category.eventId(), category.categoryId())
                .then().statusCode(404);
    }

    @Test
    void namedSeatsAreHeldShownOnTheOrderAndRefusedToTheNextBuyer() {
        Rest.Category category = Rest.createReservedCategory(2, 3);
        List<String> ids = seatIds(category);
        String buyer = Rest.newBuyer();
        String body = Rest.json(Map.of("categoryId", category.categoryId(), "seatIds", ids.subList(3, 5)));

        UUID orderId = UUID.fromString(Rest.placeRaw(buyer, Rest.newKey(), body)
                .then().statusCode(202).extract().path("orderId"));
        Rest.awaitStatus(buyer, orderId, "HELD");
        Rest.order(buyer, orderId).then().statusCode(200)
                .body("quantity", equalTo(2))
                .body("amount", equalTo(300_000))
                .body("seats", contains("B1", "B2"));
        // The map is cached for a moment, so it is asked until it shows the hold.
        await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofSeconds(1)).untilAsserted(() -> Rest.gateway()
                .get("/events/{event}/categories/{category}/seats", category.eventId(), category.categoryId())
                .then().statusCode(200)
                .body("findAll { it.status == 'HELD' }.label", contains("B1", "B2")));

        String second = Rest.newBuyer();
        UUID refused = UUID.fromString(Rest.placeRaw(second, Rest.newKey(), body)
                .then().statusCode(202).extract().path("orderId"));
        Rest.awaitStatus(second, refused, "FAILED");
        Rest.order(second, refused).then().statusCode(200).body("failureReason", equalTo("SEATS_TAKEN"));
    }

    @Test
    void seatRequestsThatContradictThemselvesAreRefusedWith400() {
        Rest.Category category = Rest.createReservedCategory(1, 10);
        List<String> ids = seatIds(category);
        String buyer = Rest.newBuyer();

        for (Map<String, Object> bad : List.<Map<String, Object>>of(
                Map.of("seatIds", List.of(ids.get(0), ids.get(0))),
                Map.of("seatIds", List.of(ids.get(0)), "quantity", 2),
                Map.of("seatIds", List.of(ids.get(0)), "bestAvailable", true),
                Map.of("seatIds", ids.subList(0, Rest.maxTicketsPerOrder() + 1)))) {
            Map<String, Object> body = new java.util.HashMap<>(bad);
            body.put("categoryId", category.categoryId());
            Rest.placeRaw(buyer, Rest.newKey(), Rest.json(body)).then().statusCode(400);
        }
    }

    private static List<String> seatIds(Rest.Category category) {
        return Rest.gateway().get("/events/{event}/categories/{category}/seats", category.eventId(), category.categoryId())
                .then().statusCode(200).extract().path("id");
    }
}
