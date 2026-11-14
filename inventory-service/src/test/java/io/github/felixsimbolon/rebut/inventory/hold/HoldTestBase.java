package io.github.felixsimbolon.rebut.inventory.hold;

import io.github.felixsimbolon.rebut.inventory.InventoryTest;
import io.github.felixsimbolon.rebut.inventory.MutableClock;
import io.github.felixsimbolon.rebut.inventory.TestClockConfig;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

@InventoryTest
abstract class HoldTestBase {

    @Autowired
    Holds holds;

    @Autowired
    CatalogRepository catalog;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MutableClock clock;

    @BeforeEach
    void resetDatabaseAndClock() {
        jdbc.sql("TRUNCATE hold, ticket_category, event, outbox, inbox").update();
        clock.set(TestClockConfig.START);
    }

    UUID category(int total) {
        UUID eventId = catalog.createEvent("Concert").id();
        return catalog.createCategory(eventId, "CAT " + UUID.randomUUID(), total, 150_000).id();
    }

    int available(UUID categoryId) {
        return catalog.category(categoryId).orElseThrow().available();
    }

    /** Tickets in each state, summed from the hold table. */
    record Counts(int available, int held, int sold, int total) {
    }

    Counts counts(UUID categoryId) {
        return jdbc.sql("""
                        SELECT c.available, c.total,
                               coalesce(sum(h.quantity) FILTER (WHERE h.status = 'HELD'), 0) AS held,
                               coalesce(sum(h.quantity) FILTER (WHERE h.status = 'CONFIRMED'), 0) AS sold
                        FROM ticket_category c LEFT JOIN hold h ON h.category_id = c.id
                        WHERE c.id = :id
                        GROUP BY c.id
                        """)
                .param("id", categoryId)
                .query((rs, row) -> new Counts(rs.getInt("available"), rs.getInt("held"), rs.getInt("sold"), rs.getInt("total")))
                .single();
    }
}
