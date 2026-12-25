package io.github.felixsimbolon.rebut.inventory.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.github.felixsimbolon.rebut.inventory.InventoryTest;
import io.github.felixsimbolon.rebut.inventory.hold.Holds;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Reserved categories through the HTTP API: the layout, the seat map and counts taken from the seats. */
@InventoryTest
class SeatCatalogApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    Holds holds;

    @BeforeEach
    void emptyDatabase() {
        jdbc.sql("TRUNCATE seat, hold, ticket_category, event, outbox, inbox").update();
    }

    @Test
    void aLayoutMakesAReservedCategoryWithOneSeatEach() throws Exception {
        String eventId = createEvent();

        String categoryId = createReserved(eventId, "{\"rows\":27,\"seatsPerRow\":2,\"section\":\"Floor\"}");

        MvcTestResult categories = mvc.get().uri("/events/" + eventId + "/categories").exchange();
        assertThat(categories).bodyJson().extractingPath("$[0].kind").isEqualTo("RESERVED");
        assertThat(categories).bodyJson().extractingPath("$[0].total").isEqualTo(54);
        assertThat(categories).bodyJson().extractingPath("$[0].available").isEqualTo(54);
        MvcTestResult seats = mvc.get().uri("/events/" + eventId + "/categories/" + categoryId + "/seats").exchange();
        assertThat(seats).hasStatusOk();
        assertThat(seats).bodyJson().extractingPath("$[0].label").isEqualTo("Floor A1");
        assertThat(seats).bodyJson().extractingPath("$[1].label").isEqualTo("Floor A2");
        assertThat(seats).bodyJson().extractingPath("$[52].label").isEqualTo("Floor AA1");
        assertThat(seats).bodyJson().extractingPath("$[0].status").isEqualTo("AVAILABLE");
    }

    @Test
    void aTotalBelowTheLayoutLeavesTheLastRowShort() throws Exception {
        String eventId = createEvent();

        assertThat(post("/admin/events/" + eventId + "/categories",
                "{\"name\":\"Stalls\",\"price\":1,\"total\":7,\"layout\":{\"rows\":2,\"seatsPerRow\":5}}"))
                .hasStatus(HttpStatus.CREATED);

        assertThat(jdbc.sql("SELECT row_label || number FROM seat ORDER BY row_label, number").query(String.class).list())
                .containsExactly("A1", "A2", "A3", "A4", "A5", "B1", "B2");
    }

    @Test
    void countsComeFromTheSeats() throws Exception {
        String eventId = createEvent();
        String categoryId = createReserved(eventId, "{\"rows\":1,\"seatsPerRow\":4}");
        holds.hold(UUID.randomUUID(), UUID.fromString(categoryId), 3);

        assertThat(mvc.get().uri("/admin/categories/" + categoryId + "/available").exchange()).bodyJson()
                .extractingPath("$.available").isEqualTo(1);
        MvcTestResult summary = mvc.get().uri("/admin/events/" + eventId + "/summary").exchange();
        assertThat(summary).bodyJson().extractingPath("$[0].available").isEqualTo(1);
        assertThat(summary).bodyJson().extractingPath("$[0].held").isEqualTo(3);
        assertThat(summary).bodyJson().extractingPath("$[0].kind").isEqualTo("RESERVED");
    }

    @Test
    void theTotalOfAReservedCategoryIsItsSeats() throws Exception {
        String eventId = createEvent();
        String categoryId = createReserved(eventId, "{\"rows\":1,\"seatsPerRow\":4}");

        assertThat(patch("/admin/categories/" + categoryId, "{\"total\":10}")).hasStatus(HttpStatus.CONFLICT);
        assertThat(patch("/admin/categories/" + categoryId, "{\"total\":4,\"price\":90000}")).hasStatusOk()
                .bodyJson().extractingPath("$.price").isEqualTo(90000);
    }

    @Test
    void badLayoutsAreRefused() throws Exception {
        String eventId = createEvent();
        String categories = "/admin/events/" + eventId + "/categories";

        assertThat(post(categories, "{\"name\":\"A\",\"price\":1,\"layout\":{\"rows\":0,\"seatsPerRow\":4}}"))
                .hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(post(categories, "{\"name\":\"A\",\"price\":1,\"layout\":{\"rows\":100,\"seatsPerRow\":100}}"))
                .hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(post(categories, "{\"name\":\"A\",\"price\":1,\"total\":5,\"layout\":{\"rows\":1,\"seatsPerRow\":4}}"))
                .hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(post(categories, "{\"name\":\"A\",\"price\":1,\"total\":4,\"layout\":{\"rows\":2,\"seatsPerRow\":4}}"))
                .hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(post(categories, "{\"name\":\"A\",\"price\":1}")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void onlyAReservedCategoryOfTheEventHasASeatMap() throws Exception {
        String eventId = createEvent();
        String reserved = createReserved(eventId, "{\"rows\":1,\"seatsPerRow\":4}");
        String general = JsonPath.read(post("/admin/events/" + eventId + "/categories",
                "{\"name\":\"B\",\"total\":5,\"price\":1}").getResponse().getContentAsString(), "$.id");

        assertThat(mvc.get().uri("/events/" + eventId + "/categories/" + general + "/seats"))
                .hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.get().uri("/events/" + createEvent() + "/categories/" + reserved + "/seats"))
                .hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void anUnsoldReservedCategoryIsDeletedWithItsSeats() throws Exception {
        String eventId = createEvent();
        String categoryId = createReserved(eventId, "{\"rows\":1,\"seatsPerRow\":4}");

        assertThat(mvc.delete().uri("/admin/categories/" + categoryId)).hasStatus(HttpStatus.NO_CONTENT);

        assertThat(jdbc.sql("SELECT count(*) FROM seat").query(Long.class).single()).isZero();
    }

    private String createEvent() throws Exception {
        return JsonPath.read(post("/admin/events", "{\"name\":\"Concert\"}").getResponse().getContentAsString(), "$.id");
    }

    private String createReserved(String eventId, String layout) throws Exception {
        MvcTestResult created = post("/admin/events/" + eventId + "/categories",
                "{\"name\":\"Stalls\",\"price\":150000,\"layout\":" + layout + "}");
        assertThat(created).hasStatus(HttpStatus.CREATED);
        return JsonPath.read(created.getResponse().getContentAsString(), "$.id");
    }

    private MvcTestResult post(String uri, String body) {
        return mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private MvcTestResult patch(String uri, String body) {
        return mvc.patch().uri(uri).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }
}
