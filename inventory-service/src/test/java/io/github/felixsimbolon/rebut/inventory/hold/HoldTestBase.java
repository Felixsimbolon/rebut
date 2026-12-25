package io.github.felixsimbolon.rebut.inventory.hold;

import static org.assertj.core.api.Assertions.assertThat;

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
        jdbc.sql("TRUNCATE seat, hold, ticket_category, event, outbox, inbox").update();
        clock.set(TestClockConfig.START);
    }

    UUID category(int total) {
        UUID eventId = catalog.createEvent("Concert").id();
        return catalog.createCategory(eventId, "CAT " + UUID.randomUUID(), total, 150_000).id();
    }

    UUID reservedCategory(int rows, int seatsPerRow) {
        UUID eventId = catalog.createEvent("Concert").id();
        return catalog.createReservedCategory(eventId, "CAT " + UUID.randomUUID(), 150_000,
                new CatalogRepository.Layout(rows, seatsPerRow, "")).id();
    }

    /** A seat by its label, "B3" for row B seat 3. */
    UUID seat(UUID categoryId, String label) {
        return jdbc.sql("SELECT id FROM seat WHERE category_id = :id AND row_label || number = :label")
                .param("id", categoryId)
                .param("label", label)
                .query(UUID.class)
                .single();
    }

    /**
     * What must hold for a reserved category at any moment: every seat is available, held or sold, a held seat
     * belongs to a held hold and a sold one to a confirmed hold of the category, and each such hold has exactly the
     * seats it asked for. One statement each, so each sees one snapshot.
     */
    void assertSeatsConsistent(UUID categoryId) {
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM seat s LEFT JOIN hold h ON h.id = s.hold_id
                        WHERE s.category_id = :id AND s.status <> 'AVAILABLE'
                          AND (h.category_id IS DISTINCT FROM s.category_id
                               OR h.status <> CASE s.status WHEN 'HELD' THEN 'HELD' ELSE 'CONFIRMED' END)
                        """).param("id", categoryId).query(Long.class).single())
                .as("seats whose hold does not match them").isZero();
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM hold h
                        WHERE h.category_id = :id AND h.status IN ('HELD', 'CONFIRMED')
                          AND h.quantity <> (SELECT count(*) FROM seat s WHERE s.hold_id = h.id)
                        """).param("id", categoryId).query(Long.class).single())
                .as("live holds without exactly their seats").isZero();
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
