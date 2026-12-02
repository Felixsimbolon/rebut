package io.github.felixsimbolon.rebut.e2e.api;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Inventory's admin endpoints, which only the compose port reaches: event dates and the sizes the code limits. */
@Tag("system")
class InventoryAdminApiTest {

    private static final int MAX_PLACE = 120;
    private static final int MAX_DESCRIPTION = 2000;

    private static RequestSpecification json() {
        return Rest.inventory().contentType(ContentType.JSON);
    }

    private static String newEvent(String extraFields) {
        return json().body("{\"name\":\"api-" + UUID.randomUUID() + "\"" + extraFields + "}")
                .post("/admin/events").then().statusCode(201).extract().path("id");
    }

    @Test
    void anEventWithAnIsoInstantKeepsItsStartDate() {
        json().body("{\"name\":\"dated\",\"startsAt\":\"2027-03-01T19:00:00Z\"}").post("/admin/events")
                .then().statusCode(201)
                .body("startsAt", equalTo("2027-03-01T19:00:00Z"))
                .body("name", equalTo("dated"));
    }

    @Test
    void anEventWithoutADateIsCreatedWithNoStartDate() {
        json().body("{\"name\":\"undated\"}").post("/admin/events").then().statusCode(201).body("startsAt", nullValue());
    }

    @Test
    void anEventWithANullDateIsCreatedWithNoStartDate() {
        json().body("{\"name\":\"undated\",\"startsAt\":null}").post("/admin/events").then().statusCode(201)
                .body("startsAt", nullValue());
    }

    @ParameterizedTest(name = "startsAt {0} is refused with 400")
    @ValueSource(strings = {"\"tomorrow\"", "\"2027-13-01T19:00:00Z\"", "\"2027-02-30T19:00:00Z\"",
            "\"2027-03-01T25:00:00Z\"", "true", "{}"})
    void aStartDateThatIsNotAnInstantIsRefusedOnCreate(String value) {
        json().body("{\"name\":\"bad date\",\"startsAt\":" + value + "}").post("/admin/events")
                .then().statusCode(400);
    }

    @Test
    void aValidLeapDayIsAcceptedAndAnInvalidOneIsNot() {
        json().body("{\"name\":\"leap\",\"startsAt\":\"2028-02-29T00:00:00Z\"}").post("/admin/events")
                .then().statusCode(201);
        json().body("{\"name\":\"not leap\",\"startsAt\":\"2027-02-29T00:00:00Z\"}").post("/admin/events")
                .then().statusCode(400);
    }

    @Test
    void editingTheStartDateChangesItAndNullClearsIt() {
        String id = newEvent(",\"startsAt\":\"2027-03-01T19:00:00Z\"");

        json().body("{\"startsAt\":\"2027-06-01T10:30:00Z\"}").patch("/admin/events/{id}", id)
                .then().statusCode(200).body("startsAt", equalTo("2027-06-01T10:30:00Z"));
        json().body("{\"startsAt\":null}").patch("/admin/events/{id}", id)
                .then().statusCode(200).body("startsAt", nullValue());
    }

    @ParameterizedTest(name = "patching startsAt to {0} is refused with 400")
    @ValueSource(strings = {"\"tomorrow\"", "\"2027-13-01T19:00:00Z\"", "123", "true", "\"\""})
    void aStartDateThatIsNotAnInstantIsRefusedOnEdit(String value) {
        String id = newEvent("");

        json().body("{\"startsAt\":" + value + "}").patch("/admin/events/{id}", id).then().statusCode(400);
    }

    @Test
    void editingWithNothingToChangeIsRefused() {
        String id = newEvent("");

        json().body("{}").patch("/admin/events/{id}", id).then().statusCode(400);
        json().body("[]").patch("/admin/events/{id}", id).then().statusCode(400);
        json().body("{\"name\":\"  \"}").patch("/admin/events/{id}", id).then().statusCode(400);
    }

    @Test
    void editingAnUnknownEventIsNotFound() {
        json().body("{\"name\":\"x\"}").patch("/admin/events/{id}", UUID.randomUUID()).then().statusCode(404);
    }

    @Test
    void venueAndCityOfExactlyTheLimitAreAcceptedAndOneMoreIsRefused() {
        String at = "x".repeat(MAX_PLACE);
        String over = "x".repeat(MAX_PLACE + 1);

        json().body("{\"name\":\"limits\",\"venue\":\"" + at + "\",\"city\":\"" + at + "\"}").post("/admin/events")
                .then().statusCode(201);
        json().body("{\"name\":\"limits\",\"venue\":\"" + over + "\"}").post("/admin/events").then().statusCode(400);
        json().body("{\"name\":\"limits\",\"city\":\"" + over + "\"}").post("/admin/events").then().statusCode(400);
    }

    @Test
    void aDescriptionOfExactlyTheLimitIsAcceptedAndOneMoreIsRefused() {
        json().body("{\"name\":\"limits\",\"description\":\"" + "d".repeat(MAX_DESCRIPTION) + "\"}")
                .post("/admin/events").then().statusCode(201);
        json().body("{\"name\":\"limits\",\"description\":\"" + "d".repeat(MAX_DESCRIPTION + 1) + "\"}")
                .post("/admin/events").then().statusCode(400);
    }

    @Test
    void anEventNeedsANonBlankName() {
        json().body("{}").post("/admin/events").then().statusCode(400);
        json().body("{\"name\":\"\"}").post("/admin/events").then().statusCode(400);
        json().body("{\"name\":\"   \"}").post("/admin/events").then().statusCode(400);
        json().body("{\"name\":").post("/admin/events").then().statusCode(400);
    }

    @Test
    void categoryTotalAndPriceMustBePositive() {
        String id = newEvent("");

        category(id, "zero total", 0, 100).then().statusCode(400);
        category(id, "negative total", -1, 100).then().statusCode(400);
        category(id, "zero price", 5, 0).then().statusCode(400);
        category(id, "negative price", 5, -1).then().statusCode(400);
        category(id, "smallest", 1, 1).then().statusCode(201);
    }

    @Test
    void aCategoryNeedsANameAndAllNumbers() {
        String id = newEvent("");

        json().body(Rest.json(Map.of("total", 5, "price", 100))).post("/admin/events/{id}/categories", id)
                .then().statusCode(400);
        json().body(Rest.json(Map.of("name", "no numbers"))).post("/admin/events/{id}/categories", id)
                .then().statusCode(400);
    }

    @Test
    void aSecondCategoryWithTheSameNameConflicts() {
        String id = newEvent("");
        category(id, "vip", 5, 100).then().statusCode(201);

        category(id, "vip", 5, 100).then().statusCode(409);
    }

    @Test
    void aCategoryForAnUnknownEventIsNotFound() {
        category(UUID.randomUUID().toString(), "vip", 5, 100).then().statusCode(404);
    }

    @Test
    void anUnknownEventHasNoSummaryAndNoCategories() {
        Rest.inventory().get("/admin/events/{id}/summary", UUID.randomUUID()).then().statusCode(404);
        Rest.inventory().get("/events/{id}", UUID.randomUUID()).then().statusCode(404);
        Rest.inventory().get("/admin/categories/{id}/available", UUID.randomUUID()).then().statusCode(404);
    }

    @Test
    void anUnknownEventCannotBeDeletedAndAnEmptyOneCan() {
        json().delete("/admin/events/{id}", UUID.randomUUID()).then().statusCode(404);
        String id = newEvent("");

        json().delete("/admin/events/{id}", id).then().statusCode(204);
        Rest.inventory().get("/events/{id}", id).then().statusCode(404);
    }

    private static io.restassured.response.Response category(String eventId, String name, int total, long price) {
        return json().body(Rest.json(Map.of("name", name, "total", total, "price", price)))
                .post("/admin/events/{id}/categories", eventId);
    }
}
