package io.github.felixsimbolon.rebut.inventory.hold;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class AvailableTests extends HoldTestBase {

    @Autowired
    MockMvcTester mvc;

    @Test
    void givesTheAvailableCountOfOneCategory() {
        UUID event = catalog.createEvent("Concert").id();
        UUID front = catalog.createCategory(event, "Front", 10, 150_000).id();
        UUID back = catalog.createCategory(event, "Back", 20, 90_000).id();
        holds.hold(UUID.randomUUID(), front, 3);

        var result = mvc.get().uri("/admin/categories/" + front + "/available").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.categoryId").isEqualTo(front.toString());
        assertThat(result).bodyJson().extractingPath("$.available").isEqualTo(7);
        assertThat(result).bodyJson().extractingPath("$.name").isEqualTo("Front");
        assertThat(mvc.get().uri("/admin/categories/" + back + "/available").exchange())
                .bodyJson().extractingPath("$.available").isEqualTo(20);
    }

    @Test
    void readsTheDatabaseNotTheCache() {
        UUID event = catalog.createEvent("Concert").id();
        UUID category = catalog.createCategory(event, "Front", 10, 150_000).id();
        assertThat(mvc.get().uri("/events/" + event + "/categories").exchange()).hasStatusOk();
        holds.hold(UUID.randomUUID(), category, 4);

        var result = mvc.get().uri("/admin/categories/" + category + "/available").exchange();

        assertThat(result).bodyJson().extractingPath("$.available").isEqualTo(6);
    }

    @Test
    void unknownCategoryIsNotFound() {
        assertThat(mvc.get().uri("/admin/categories/" + UUID.randomUUID() + "/available").exchange())
                .hasStatus(HttpStatus.NOT_FOUND);
    }
}
