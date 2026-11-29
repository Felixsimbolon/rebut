package io.github.felixsimbolon.rebut.inventory.catalog;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class CatalogRepository {

    public record Event(UUID id, String name) {
    }

    public record Category(UUID id, String name, int total, int available, long price) {
    }

    /** Tickets of one category in each state, summed from the hold table. */
    public record Summary(UUID id, String name, int total, int available, long held, long sold) {
    }

    private final JdbcClient jdbc;

    public CatalogRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Event createEvent(String name) {
        return jdbc.sql("INSERT INTO event (name) VALUES (:name) RETURNING id, name")
                .param("name", name)
                .query(Event.class)
                .single();
    }

    public boolean eventExists(UUID eventId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM event WHERE id = :id)")
                .param("id", eventId)
                .query(Boolean.class)
                .single();
    }

    /** Throws DuplicateKeyException for a repeated name, DataIntegrityViolationException for an unknown event. */
    public Category createCategory(UUID eventId, String name, int total, long price) {
        return jdbc.sql("""
                        INSERT INTO ticket_category (event_id, name, total, available, price)
                        VALUES (:eventId, :name, :total, :total, :price)
                        RETURNING id, name, total, available, price
                        """)
                .param("eventId", eventId)
                .param("name", name)
                .param("total", total)
                .param("price", price)
                .query(Category.class)
                .single();
    }

    public List<Category> categoriesOf(UUID eventId) {
        return jdbc.sql("""
                        SELECT id, name, total, available, price FROM ticket_category
                        WHERE event_id = :eventId ORDER BY name
                        """)
                .param("eventId", eventId)
                .query(Category.class)
                .list();
    }

    /** One statement, so available, held and sold of a category come from the same snapshot. */
    public List<Summary> summaryOf(UUID eventId) {
        return jdbc.sql("""
                        SELECT c.id, c.name, c.total, c.available,
                               COALESCE(SUM(h.quantity) FILTER (WHERE h.status = 'HELD'), 0) AS held,
                               COALESCE(SUM(h.quantity) FILTER (WHERE h.status = 'CONFIRMED'), 0) AS sold
                        FROM ticket_category c LEFT JOIN hold h ON h.category_id = c.id
                        WHERE c.event_id = :eventId
                        GROUP BY c.id
                        ORDER BY c.name
                        """)
                .param("eventId", eventId)
                .query(Summary.class)
                .list();
    }

    public Optional<Category> category(UUID categoryId) {
        return jdbc.sql("SELECT id, name, total, available, price FROM ticket_category WHERE id = :id")
                .param("id", categoryId)
                .query(Category.class)
                .optional();
    }
}
