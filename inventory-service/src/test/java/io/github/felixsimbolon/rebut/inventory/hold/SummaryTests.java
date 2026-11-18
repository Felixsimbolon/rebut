package io.github.felixsimbolon.rebut.inventory.hold;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class SummaryTests extends HoldTestBase {

    @Autowired
    MockMvcTester mvc;

    @Test
    void listsAvailableHeldAndSoldPerCategory() {
        UUID event = catalog.createEvent("Concert").id();
        UUID front = catalog.createCategory(event, "Front", 10, 150_000).id();
        UUID back = catalog.createCategory(event, "Back", 20, 90_000).id();
        UUID sold = UUID.randomUUID();
        holds.hold(sold, front, 3);
        holds.confirm(sold);
        holds.hold(UUID.randomUUID(), front, 2);
        UUID released = UUID.randomUUID();
        holds.hold(released, back, 4);
        holds.release(released);

        var result = mvc.get().uri("/admin/events/" + event + "/summary").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$[0].name").isEqualTo("Back");
        assertThat(result).bodyJson().extractingPath("$[0].total").isEqualTo(20);
        assertThat(result).bodyJson().extractingPath("$[0].available").isEqualTo(20);
        assertThat(result).bodyJson().extractingPath("$[0].held").isEqualTo(0);
        assertThat(result).bodyJson().extractingPath("$[0].sold").isEqualTo(0);
        assertThat(result).bodyJson().extractingPath("$[1].name").isEqualTo("Front");
        assertThat(result).bodyJson().extractingPath("$[1].total").isEqualTo(10);
        assertThat(result).bodyJson().extractingPath("$[1].available").isEqualTo(5);
        assertThat(result).bodyJson().extractingPath("$[1].held").isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$[1].sold").isEqualTo(3);
        assertThat(result).bodyJson().extractingPath("$[1].id").isEqualTo(front.toString());
    }

    @Test
    void readsTheDatabaseNotTheCache() {
        UUID event = catalog.createEvent("Concert").id();
        UUID category = catalog.createCategory(event, "Front", 10, 150_000).id();
        // Fill the cache with the full count, then take tickets without evicting it.
        assertThat(mvc.get().uri("/events/" + event + "/categories").exchange()).hasStatusOk();
        holds.hold(UUID.randomUUID(), category, 4);

        var result = mvc.get().uri("/admin/events/" + event + "/summary").exchange();

        assertThat(result).bodyJson().extractingPath("$[0].available").isEqualTo(6);
        assertThat(result).bodyJson().extractingPath("$[0].held").isEqualTo(4);
    }

    @Test
    void unknownEventIsNotFound() {
        assertThat(mvc.get().uri("/admin/events/" + UUID.randomUUID() + "/summary").exchange())
                .hasStatus(HttpStatus.NOT_FOUND);
    }
}
