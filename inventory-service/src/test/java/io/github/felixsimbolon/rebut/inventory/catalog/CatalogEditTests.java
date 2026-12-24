package io.github.felixsimbolon.rebut.inventory.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

/** Listing, renaming, editing and deleting events and categories. The hold table decides what may go. */
@InventoryTest
class CatalogEditTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    CatalogRepository catalog;

    @Autowired
    Holds holds;

    @BeforeEach
    void emptyDatabase() {
        jdbc.sql("TRUNCATE seat, hold, ticket_category, event, outbox, inbox").update();
    }

    @Test
    void eventsAreListedNewestFirstWithTheirCreationTime() {
        UUID first = createEvent("First");
        UUID second = createEvent("Second");

        MvcTestResult list = mvc.get().uri("/events").exchange();

        assertThat(list).hasStatusOk();
        assertThat(list).bodyJson().extractingPath("$.length()").isEqualTo(2);
        assertThat(list).bodyJson().extractingPath("$[0].id").isEqualTo(second.toString());
        assertThat(list).bodyJson().extractingPath("$[0].name").isEqualTo("Second");
        assertThat(list).bodyJson().extractingPath("$[0].createdAt").isNotNull();
        assertThat(list).bodyJson().extractingPath("$[1].id").isEqualTo(first.toString());
    }

    @Test
    void noEventsIsAnEmptyList() {
        MvcTestResult list = mvc.get().uri("/events").exchange();

        assertThat(list).hasStatusOk();
        assertThat(list).bodyJson().extractingPath("$.length()").isEqualTo(0);
    }

    @Test
    void anEventCanBeRenamed() {
        UUID event = createEvent("Concert");

        MvcTestResult renamed = patch("/admin/events/" + event, "{\"name\":\"Concert 2\"}");

        assertThat(renamed).hasStatusOk();
        assertThat(renamed).bodyJson().extractingPath("$.id").isEqualTo(event.toString());
        assertThat(renamed).bodyJson().extractingPath("$.name").isEqualTo("Concert 2");
        assertThat(renamed).bodyJson().extractingPath("$.createdAt").isNotNull();
        assertThat(mvc.get().uri("/events").exchange()).bodyJson().extractingPath("$[0].name").isEqualTo("Concert 2");
    }

    @Test
    void renamingNeedsAKnownEventAndANonBlankName() {
        UUID event = createEvent("Concert");

        assertThat(patch("/admin/events/" + UUID.randomUUID(), "{\"name\":\"X\"}")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(patch("/admin/events/" + event, "{\"name\":\"  \"}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(patch("/admin/events/" + event, "{}")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void anEventWithoutHoldsIsDeletedWithItsCategories() {
        UUID event = createEvent("Concert");
        createCategory(event, "CAT 1", 10, 100_000);
        createCategory(event, "CAT 2", 10, 50_000);

        assertThat(mvc.delete().uri("/admin/events/" + event).exchange()).hasStatus(HttpStatus.NO_CONTENT);

        assertThat(count("event")).isZero();
        assertThat(count("ticket_category")).isZero();
        assertThat(mvc.get().uri("/events/" + event + "/categories").exchange()).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void deletingAnUnknownEventIsNotFound() {
        assertThat(mvc.delete().uri("/admin/events/" + UUID.randomUUID()).exchange()).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void anEventWithAnyHoldRowIsKeptWithAllItsCategories() {
        UUID event = createEvent("Concert");
        UUID withHold = createCategory(event, "CAT 1", 10, 100_000);
        createCategory(event, "CAT 2", 10, 50_000);
        holds.hold(UUID.randomUUID(), withHold, 1);
        holds.release(holds.hold(UUID.randomUUID(), withHold, 1).orderId());

        MvcTestResult refused = mvc.delete().uri("/admin/events/" + event).exchange();

        assertThat(refused).hasStatus(HttpStatus.CONFLICT);
        assertThat(refused).bodyJson().extractingPath("$.message").asString().isNotBlank();
        assertThat(count("event")).isEqualTo(1);
        assertThat(count("ticket_category")).isEqualTo(2);
    }

    @Test
    void aRejectedHoldAlsoKeepsTheEvent() {
        UUID event = createEvent("Concert");
        UUID category = createCategory(event, "CAT 1", 1, 100_000);
        holds.hold(UUID.randomUUID(), category, 1);
        holds.hold(UUID.randomUUID(), category, 1);

        assertThat(mvc.delete().uri("/admin/events/" + event).exchange()).hasStatus(HttpStatus.CONFLICT);
        assertThat(count("event")).isEqualTo(1);
    }

    @Test
    void aCategoryCanBeRenamedAndRepriced() {
        UUID event = createEvent("Concert");
        UUID category = createCategory(event, "CAT 1", 10, 100_000);

        MvcTestResult edited = patch("/admin/categories/" + category, "{\"name\":\"VIP\",\"price\":250000}");

        assertThat(edited).hasStatusOk();
        assertThat(edited).bodyJson().extractingPath("$.id").isEqualTo(category.toString());
        assertThat(edited).bodyJson().extractingPath("$.name").isEqualTo("VIP");
        assertThat(edited).bodyJson().extractingPath("$.price").isEqualTo(250000);
        assertThat(edited).bodyJson().extractingPath("$.total").isEqualTo(10);
        assertThat(edited).bodyJson().extractingPath("$.available").isEqualTo(10);
    }

    @Test
    void aBiggerTotalAddsTheDifferenceToAvailable() {
        UUID event = createEvent("Concert");
        UUID category = createCategory(event, "CAT 1", 10, 100_000);
        holds.hold(UUID.randomUUID(), category, 4);

        MvcTestResult edited = patch("/admin/categories/" + category, "{\"total\":25}");

        assertThat(edited).hasStatusOk();
        assertThat(edited).bodyJson().extractingPath("$.total").isEqualTo(25);
        assertThat(edited).bodyJson().extractingPath("$.available").isEqualTo(21);
    }

    @Test
    void aSmallerTotalDownToHeldPlusSoldIsAllowed() {
        UUID event = createEvent("Concert");
        UUID category = createCategory(event, "CAT 1", 10, 100_000);
        UUID sold = UUID.randomUUID();
        holds.hold(sold, category, 3);
        holds.confirm(sold);
        holds.hold(UUID.randomUUID(), category, 2);

        MvcTestResult edited = patch("/admin/categories/" + category, "{\"total\":5}");

        assertThat(edited).hasStatusOk();
        assertThat(edited).bodyJson().extractingPath("$.total").isEqualTo(5);
        assertThat(edited).bodyJson().extractingPath("$.available").isEqualTo(0);
    }

    @Test
    void aTotalBelowHeldPlusSoldIsRefusedAndSaysWhy() {
        UUID event = createEvent("Concert");
        UUID category = createCategory(event, "CAT 1", 10, 100_000);
        UUID sold = UUID.randomUUID();
        holds.hold(sold, category, 3);
        holds.confirm(sold);
        holds.hold(UUID.randomUUID(), category, 2);

        MvcTestResult refused = patch("/admin/categories/" + category, "{\"name\":\"Renamed\",\"total\":4}");

        assertThat(refused).hasStatus(HttpStatus.CONFLICT);
        assertThat(refused).bodyJson().extractingPath("$.message").asString()
                .contains("2 tickets are held", "3 are sold");
        assertThat(catalog.category(category).orElseThrow())
                .as("nothing of a refused edit is applied, not even the name")
                .isEqualTo(new CatalogRepository.Category(category, "CAT 1", 10, 5, 100_000, "GENERAL"));
    }

    @Test
    void aNameAnotherCategoryOfTheEventHasIsRefused() {
        UUID event = createEvent("Concert");
        createCategory(event, "CAT 1", 10, 100_000);
        UUID second = createCategory(event, "CAT 2", 10, 100_000);

        assertThat(patch("/admin/categories/" + second, "{\"name\":\"CAT 1\"}")).hasStatus(HttpStatus.CONFLICT);
        assertThat(patch("/admin/categories/" + second, "{\"name\":\"CAT 2\"}")).hasStatusOk();
    }

    @Test
    void editingNeedsAKnownCategoryAndUsableValues() {
        UUID event = createEvent("Concert");
        UUID category = createCategory(event, "CAT 1", 10, 100_000);

        assertThat(patch("/admin/categories/" + UUID.randomUUID(), "{\"price\":5}")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(patch("/admin/categories/" + UUID.randomUUID(), "{\"total\":5}")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(patch("/admin/categories/" + category, "{\"total\":0}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(patch("/admin/categories/" + category, "{\"total\":-3}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(patch("/admin/categories/" + category, "{\"price\":0}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(patch("/admin/categories/" + category, "{\"name\":\" \"}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(patch("/admin/categories/" + category, "{}")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void theCachedCategoryListShowsAnEditRightAway() {
        UUID event = createEvent("Concert");
        UUID category = createCategory(event, "CAT 1", 10, 100_000);
        assertThat(mvc.get().uri("/events/" + event + "/categories").exchange())
                .bodyJson().extractingPath("$[0].price").isEqualTo(100000);

        patch("/admin/categories/" + category, "{\"price\":120000,\"total\":12}");

        MvcTestResult list = mvc.get().uri("/events/" + event + "/categories").exchange();
        assertThat(list).bodyJson().extractingPath("$[0].price").isEqualTo(120000);
        assertThat(list).bodyJson().extractingPath("$[0].available").isEqualTo(12);
    }

    @Test
    void aCategoryWithoutHoldsIsDeletedAndTheCachedListDropsIt() {
        UUID event = createEvent("Concert");
        UUID category = createCategory(event, "CAT 1", 10, 100_000);
        createCategory(event, "CAT 2", 10, 100_000);
        assertThat(mvc.get().uri("/events/" + event + "/categories").exchange())
                .bodyJson().extractingPath("$.length()").isEqualTo(2);

        assertThat(mvc.delete().uri("/admin/categories/" + category).exchange()).hasStatus(HttpStatus.NO_CONTENT);

        MvcTestResult list = mvc.get().uri("/events/" + event + "/categories").exchange();
        assertThat(list).bodyJson().extractingPath("$.length()").isEqualTo(1);
        assertThat(list).bodyJson().extractingPath("$[0].name").isEqualTo("CAT 2");
    }

    @Test
    void aCategoryWithAnyHoldRowIsKept() {
        UUID event = createEvent("Concert");
        UUID category = createCategory(event, "CAT 1", 10, 100_000);
        holds.hold(UUID.randomUUID(), category, 1);

        MvcTestResult refused = mvc.delete().uri("/admin/categories/" + category).exchange();

        assertThat(refused).hasStatus(HttpStatus.CONFLICT);
        assertThat(refused).bodyJson().extractingPath("$.message").asString().isNotBlank();
        assertThat(count("ticket_category")).isEqualTo(1);
    }

    @Test
    void deletingAnUnknownCategoryIsNotFound() {
        assertThat(mvc.delete().uri("/admin/categories/" + UUID.randomUUID()).exchange()).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void aHoldForADeletedCategoryIsTurnedAwayAsUnknown() {
        UUID event = createEvent("Concert");
        UUID category = createCategory(event, "CAT 1", 10, 100_000);
        mvc.delete().uri("/admin/categories/" + category).exchange();

        assertThat(catalog.category(category)).isEmpty();
        assertThatThrownBy(() -> holds.hold(UUID.randomUUID(), category, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private UUID createEvent(String name) {
        MvcTestResult result = post("/admin/events", "{\"name\":\"" + name + "\"}");
        assertThat(result).hasStatus(HttpStatus.CREATED);
        return UUID.fromString(read(result, "$.id"));
    }

    private UUID createCategory(UUID event, String name, int total, long price) {
        MvcTestResult result = post("/admin/events/" + event + "/categories",
                "{\"name\":\"" + name + "\",\"total\":" + total + ",\"price\":" + price + "}");
        assertThat(result).hasStatus(HttpStatus.CREATED);
        return UUID.fromString(read(result, "$.id"));
    }

    private long count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }

    private static String read(MvcTestResult result, String path) {
        try {
            return JsonPath.read(result.getResponse().getContentAsString(), path);
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private MvcTestResult post(String uri, String json) {
        return mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private MvcTestResult patch(String uri, String json) {
        return mvc.patch().uri(uri).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }
}
