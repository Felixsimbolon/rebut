package io.github.felixsimbolon.rebut.inventory.catalog;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class CatalogRepository {

    public record Event(UUID id, String name) {
    }

    /** An event as the storefront lists it; Event stays as it was so the create response does not change. */
    public record EventListing(UUID id, String name, Instant createdAt) {
    }

    public record Category(UUID id, String name, int total, int available, long price) {
    }

    /** A category after an edit, with the event whose cached list is now stale. */
    public record EditedCategory(Category category, UUID eventId) {
    }

    /** Tickets of a category that are held or sold, which is what a smaller total may not cut into. */
    public record Committed(long held, long sold) {
    }

    /** Tickets of one category in each state, summed from the hold table. */
    public record Summary(UUID id, String name, int total, int available, long held, long sold) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public CatalogRepository(JdbcClient jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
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

    public List<EventListing> events() {
        return jdbc.sql("SELECT id, name, created_at FROM event ORDER BY created_at DESC, id DESC")
                .query(CatalogRepository::mapListing)
                .list();
    }

    public Optional<EventListing> renameEvent(UUID eventId, String name) {
        return jdbc.sql("UPDATE event SET name = :name WHERE id = :id RETURNING id, name, created_at")
                .param("name", name)
                .param("id", eventId)
                .query(CatalogRepository::mapListing)
                .optional();
    }

    /**
     * Deletes the event and its categories in one transaction. The hold foreign key is the guard: a hold row of any
     * status, including one inserted a moment ago by another transaction, makes the category delete fail and the
     * whole transaction roll back.
     *
     * @return false when the event does not exist
     * @throws org.springframework.dao.DataIntegrityViolationException when a category of the event has a hold row
     */
    public boolean deleteEvent(UUID eventId) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            jdbc.sql("DELETE FROM ticket_category WHERE event_id = :id").param("id", eventId).update();
            return jdbc.sql("DELETE FROM event WHERE id = :id").param("id", eventId).update() == 1;
        }));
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

    /**
     * One statement, so a new total moves available by the same amount and is refused when that would put available
     * below zero. Empty when the category does not exist or the new total would cut into held or sold tickets. A
     * null argument leaves that column as it is.
     *
     * @throws org.springframework.dao.DuplicateKeyException for a name another category of the event already has
     */
    public Optional<EditedCategory> updateCategory(UUID categoryId, String name, Long price, Integer total) {
        return jdbc.sql("""
                        UPDATE ticket_category
                        SET name = COALESCE(CAST(:name AS text), name),
                            price = COALESCE(CAST(:price AS bigint), price),
                            total = COALESCE(CAST(:total AS integer), total),
                            available = available + (COALESCE(CAST(:total AS integer), total) - total)
                        WHERE id = :id AND available + (COALESCE(CAST(:total AS integer), total) - total) >= 0
                        RETURNING id, name, total, available, price, event_id
                        """)
                .param("name", name, Types.VARCHAR)
                .param("price", price, Types.BIGINT)
                .param("total", total, Types.INTEGER)
                .param("id", categoryId)
                .query(CatalogRepository::mapEdited)
                .optional();
    }

    /**
     * @return the event of the deleted category, empty when there was no such category
     * @throws org.springframework.dao.DataIntegrityViolationException when the category has a hold row
     */
    public Optional<UUID> deleteCategory(UUID categoryId) {
        return jdbc.sql("DELETE FROM ticket_category WHERE id = :id RETURNING event_id")
                .param("id", categoryId)
                .query(UUID.class)
                .optional();
    }

    public Committed committed(UUID categoryId) {
        return jdbc.sql("""
                        SELECT COALESCE(SUM(quantity) FILTER (WHERE status = 'HELD'), 0) AS held,
                               COALESCE(SUM(quantity) FILTER (WHERE status = 'CONFIRMED'), 0) AS sold
                        FROM hold WHERE category_id = :id
                        """)
                .param("id", categoryId)
                .query((rs, row) -> new Committed(rs.getLong("held"), rs.getLong("sold")))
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

    private static EventListing mapListing(ResultSet rs, int row) throws SQLException {
        return new EventListing(rs.getObject("id", UUID.class), rs.getString("name"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }

    private static EditedCategory mapEdited(ResultSet rs, int row) throws SQLException {
        return new EditedCategory(
                new Category(rs.getObject("id", UUID.class), rs.getString("name"), rs.getInt("total"),
                        rs.getInt("available"), rs.getLong("price")),
                rs.getObject("event_id", UUID.class));
    }
}
