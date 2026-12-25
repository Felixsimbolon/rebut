package io.github.felixsimbolon.rebut.inventory.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.github.felixsimbolon.rebut.inventory.InventoryTest;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.Change;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.Details;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.EventListing;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.EventPatch;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** The optional venue, city, start time and description of an event. */
@InventoryTest
class CatalogDetailsTests {

    private static final String FULL = """
            {"name":"Jazz night","venue":"Gedung Kesenian","city":"Jakarta",
             "startsAt":"2027-03-01T19:00:00Z","description":"An evening of jazz."}""";

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    CatalogRepository catalog;

    @BeforeEach
    void emptyDatabase() {
        jdbc.sql("TRUNCATE seat, hold, ticket_category, event, outbox, inbox").update();
    }

    @Test
    void anEventIsCreatedWithItsDetailsAndShownByTheListAndById() {
        MvcTestResult created = post("/admin/events", FULL);

        assertThat(created).hasStatus(HttpStatus.CREATED);
        String id = JsonPath.read(body(created), "$.id");
        assertDetails(created, "Jazz night", "Gedung Kesenian", "Jakarta", "2027-03-01T19:00:00Z", "An evening of jazz.");
        assertThat(created).bodyJson().extractingPath("$.createdAt").isNotNull();

        MvcTestResult one = mvc.get().uri("/events/" + id).exchange();
        assertThat(one).hasStatusOk();
        assertThat(one).bodyJson().extractingPath("$.id").isEqualTo(id);
        assertThat(one).bodyJson().extractingPath("$.createdAt").isNotNull();
        assertDetails(one, "Jazz night", "Gedung Kesenian", "Jakarta", "2027-03-01T19:00:00Z", "An evening of jazz.");

        MvcTestResult list = mvc.get().uri("/events").exchange();
        assertThat(list).bodyJson().extractingPath("$[0].venue").isEqualTo("Gedung Kesenian");
        assertThat(list).bodyJson().extractingPath("$[0].startsAt").isEqualTo("2027-03-01T19:00:00Z");
    }

    @Test
    void anEventWithoutDetailsHasThemAsNull() {
        UUID id = create("{\"name\":\"Plain\"}");

        MvcTestResult one = mvc.get().uri("/events/" + id).exchange();

        assertThat(one).hasStatusOk();
        assertDetails(one, "Plain", null, null, null, null);
        assertThat(body(one)).contains("\"venue\":null", "\"city\":null", "\"startsAt\":null", "\"description\":null");
        assertThat(mvc.get().uri("/events").exchange()).bodyJson().extractingPath("$[0].city").isNull();
    }

    @Test
    void aRowFromBeforeTheMigrationReadsAsAnEventWithoutDetails() {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO event (id, name) VALUES (:id, 'Old')").param("id", id).update();

        EventListing event = catalog.event(id).orElseThrow();

        assertThat(event.name()).isEqualTo("Old");
        assertThat(event).extracting(EventListing::venue, EventListing::city, EventListing::startsAt,
                EventListing::description).containsOnlyNulls();
    }

    @Test
    void anUnknownEventIsAProblemDetailNotFound() {
        MvcTestResult missing = mvc.get().uri("/events/" + UUID.randomUUID()).exchange();

        assertThat(missing).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(missing).bodyJson().extractingPath("$.status").isEqualTo(404);
        assertThat(missing).bodyJson().extractingPath("$.detail").asString().contains("not found");
    }

    @Test
    void theCategoriesRouteIsNotShadowedByTheEventRoute() {
        UUID id = create(FULL);

        assertThat(mvc.get().uri("/events/" + id + "/categories").exchange()).hasStatusOk();
    }

    @Test
    void aPatchChangesOnlyTheFieldsItCarries() {
        UUID id = create(FULL);

        MvcTestResult patched = patch(id, "{\"city\":\"Bandung\"}");

        assertThat(patched).hasStatusOk();
        assertDetails(patched, "Jazz night", "Gedung Kesenian", "Bandung", "2027-03-01T19:00:00Z", "An evening of jazz.");
        assertDetails(mvc.get().uri("/events/" + id).exchange(), "Jazz night", "Gedung Kesenian", "Bandung",
                "2027-03-01T19:00:00Z", "An evening of jazz.");
    }

    @Test
    void aPatchCanSetEveryFieldAtOnce() {
        UUID id = create("{\"name\":\"Plain\"}");

        MvcTestResult patched = patch(id, FULL.replace("Jazz night", "Blues night"));

        assertThat(patched).hasStatusOk();
        assertDetails(patched, "Blues night", "Gedung Kesenian", "Jakarta", "2027-03-01T19:00:00Z", "An evening of jazz.");
    }

    @Test
    void aFieldSentAsNullIsCleared() {
        UUID id = create(FULL);

        MvcTestResult patched = patch(id, "{\"venue\":null,\"startsAt\":null,\"description\":null}");

        assertThat(patched).hasStatusOk();
        assertDetails(patched, "Jazz night", null, "Jakarta", null, null);
        assertDetails(mvc.get().uri("/events/" + id).exchange(), "Jazz night", null, "Jakarta", null, null);
    }

    @Test
    void theNameCannotBeClearedOrBlanked() {
        UUID id = create(FULL);

        assertThat(patch(id, "{\"name\":null}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(patch(id, "{\"name\":\"  \"}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(patch(id, "{\"name\":5}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(mvc.get().uri("/events/" + id).exchange()).bodyJson().extractingPath("$.name")
                .isEqualTo("Jazz night");
    }

    @Test
    void aPatchWithNothingToChangeOrNothingValidChangesNothing() {
        UUID id = create(FULL);

        assertThat(patch(id, "{}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(patch(id, "{\"unknown\":1}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(patch(id, "[]")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(patch(id, "{\"city\":\"Bandung\",\"startsAt\":\"soon\"}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertDetails(mvc.get().uri("/events/" + id).exchange(), "Jazz night", "Gedung Kesenian", "Jakarta",
                "2027-03-01T19:00:00Z", "An evening of jazz.");
    }

    @Test
    void patchingAnUnknownEventIsNotFound() {
        assertThat(patch(UUID.randomUUID(), "{\"city\":\"Bandung\"}")).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void textLongerThanTheLimitIsRefusedOnCreateAndOnPatch() {
        UUID id = create(FULL);
        String venue = "v".repeat(121);
        String description = "d".repeat(2001);

        assertThat(post("/admin/events", "{\"name\":\"X\",\"venue\":\"" + venue + "\"}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(post("/admin/events", "{\"name\":\"X\",\"city\":\"" + venue + "\"}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(post("/admin/events", "{\"name\":\"X\",\"description\":\"" + description + "\"}"))
                .hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(patch(id, "{\"venue\":\"" + venue + "\"}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(patch(id, "{\"city\":\"" + venue + "\"}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(patch(id, "{\"description\":\"" + description + "\"}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void textAtTheLimitIsAccepted() {
        String venue = "v".repeat(120);
        String description = "d".repeat(2000);

        MvcTestResult created = post("/admin/events",
                "{\"name\":\"X\",\"venue\":\"" + venue + "\",\"city\":\"" + venue + "\",\"description\":\"" + description + "\"}");

        assertThat(created).hasStatus(HttpStatus.CREATED);
        UUID id = UUID.fromString(JsonPath.read(body(created), "$.id"));
        assertThat(patch(id, "{\"venue\":\"" + venue + "\",\"description\":\"" + description + "\"}")).hasStatusOk();
    }

    @Test
    void aBlankNameOrAStartTimeThatIsNotAnInstantIsRefusedOnCreate() {
        assertThat(post("/admin/events", "{\"name\":\" \"}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(post("/admin/events", "{\"venue\":\"Hall\"}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(post("/admin/events", "{\"name\":\"X\",\"startsAt\":\"next friday\"}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(count()).isZero();
    }

    @Test
    void theRepositoryKeepsTheInstantAcrossTheDatabase() {
        Instant start = Instant.parse("2027-05-06T12:30:15Z");
        EventListing created = catalog.createEvent("Gig", new Details("Hall", "Surabaya", start, "Loud"));

        assertThat(catalog.event(created.id()).orElseThrow().startsAt()).isEqualTo(start);

        EventListing cleared = catalog.updateEvent(created.id(),
                new EventPatch(null, null, new Change<>(null), new Change<>(null), null)).orElseThrow();
        assertThat(cleared.city()).isNull();
        assertThat(cleared.startsAt()).isNull();
        assertThat(cleared.venue()).isEqualTo("Hall");
        assertThat(cleared.description()).isEqualTo("Loud");
    }

    private void assertDetails(MvcTestResult result, String name, String venue, String city, String startsAt,
            String description) {
        assertThat(result).bodyJson().extractingPath("$.name").isEqualTo(name);
        assertThat(result).bodyJson().extractingPath("$.venue").isEqualTo(venue);
        assertThat(result).bodyJson().extractingPath("$.city").isEqualTo(city);
        assertThat(result).bodyJson().extractingPath("$.startsAt").isEqualTo(startsAt);
        assertThat(result).bodyJson().extractingPath("$.description").isEqualTo(description);
    }

    private long count() {
        return jdbc.sql("SELECT count(*) FROM event").query(Long.class).single();
    }

    private UUID create(String json) {
        MvcTestResult result = post("/admin/events", json);
        assertThat(result).hasStatus(HttpStatus.CREATED);
        return UUID.fromString(JsonPath.read(body(result), "$.id"));
    }

    private static String body(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private MvcTestResult post(String uri, String json) {
        return mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private MvcTestResult patch(UUID id, String json) {
        return mvc.patch().uri("/admin/events/" + id).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }
}
