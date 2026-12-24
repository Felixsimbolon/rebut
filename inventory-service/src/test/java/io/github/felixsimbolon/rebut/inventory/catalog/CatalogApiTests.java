package io.github.felixsimbolon.rebut.inventory.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.github.felixsimbolon.rebut.inventory.InventoryTest;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@InventoryTest
class CatalogApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void emptyDatabase() {
        jdbc.sql("TRUNCATE seat, hold, ticket_category, event, outbox, inbox").update();
    }

    @Test
    void newCategoryStartsWithEveryTicketAvailable() {
        String eventId = createEvent("Concert");

        assertThat(post("/admin/events/" + eventId + "/categories", "{\"name\":\"CAT 1\",\"total\":100,\"price\":150000}"))
                .hasStatus(HttpStatus.CREATED);

        MvcTestResult categories = mvc.get().uri("/events/" + eventId + "/categories").exchange();
        assertThat(categories).hasStatusOk();
        assertThat(categories).bodyJson().extractingPath("$[0].name").isEqualTo("CAT 1");
        assertThat(categories).bodyJson().extractingPath("$[0].total").isEqualTo(100);
        assertThat(categories).bodyJson().extractingPath("$[0].available").isEqualTo(100);
        assertThat(categories).bodyJson().extractingPath("$[0].price").isEqualTo(150000);
    }

    @Test
    void categoryNeedsAtLeastOneTicket() {
        String eventId = createEvent("Concert");

        assertThat(post("/admin/events/" + eventId + "/categories", "{\"name\":\"CAT 1\",\"total\":0,\"price\":150000}"))
                .hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void categoryNeedsAPrice() {
        String eventId = createEvent("Concert");

        assertThat(post("/admin/events/" + eventId + "/categories", "{\"name\":\"CAT 1\",\"total\":10}"))
                .hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(post("/admin/events/" + eventId + "/categories", "{\"name\":\"CAT 1\",\"total\":10,\"price\":0}"))
                .hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void categoryNameIsUniqueWithinAnEvent() {
        String eventId = createEvent("Concert");
        post("/admin/events/" + eventId + "/categories", "{\"name\":\"CAT 1\",\"total\":10,\"price\":150000}");

        assertThat(post("/admin/events/" + eventId + "/categories", "{\"name\":\"CAT 1\",\"total\":20,\"price\":150000}"))
                .hasStatus(HttpStatus.CONFLICT);
    }

    @Test
    void unknownEventIsNotFound() {
        String unknown = UUID.randomUUID().toString();

        assertThat(post("/admin/events/" + unknown + "/categories", "{\"name\":\"CAT 1\",\"total\":10,\"price\":150000}"))
                .hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.get().uri("/events/" + unknown + "/categories")).hasStatus(HttpStatus.NOT_FOUND);
    }

    private String createEvent(String name) {
        MvcTestResult result = post("/admin/events", "{\"name\":\"" + name + "\"}");
        assertThat(result).hasStatus(HttpStatus.CREATED);
        try {
            return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private MvcTestResult post(String uri, String json) {
        return mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }
}
