package io.github.felixsimbolon.rebut.inventory.catalog;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class CatalogRepository {

    /** An event as the storefront shows it; the details are null for events that never got any. */
    public record EventListing(UUID id, String name, Instant createdAt, String venue, String city, Instant startsAt,
            String description) {
    }

    /** What the admin sends when creating an event; a null field is stored as null. */
    public record Details(String venue, String city, Instant startsAt, String description) {
    }

    /** One field of a patch. A Change holding null clears the column; a field that is null instead of a Change stays. */
    public record Change<T>(T value) {
    }

    public record EventPatch(Change<String> name, Change<String> venue, Change<String> city, Change<Instant> startsAt,
            Change<String> description) {

        public boolean isEmpty() {
            return name == null && venue == null && city == null && startsAt == null && description == null;
        }
    }

    public record Category(UUID id, String name, int total, int available, long price, String kind) {

        public static final String RESERVED = "RESERVED";

        public boolean reserved() {
            return RESERVED.equals(kind);
        }
    }

    /**
     * Rows A, B, C and on, each numbered 1 to seatsPerRow. Row A is the nearest to the stage. seats may be fewer
     * than rows times seatsPerRow, which leaves the last row short.
     */
    public record Layout(int rows, int seatsPerRow, String section, int seats) {

        public Layout(int rows, int seatsPerRow, String section) {
            this(rows, seatsPerRow, section, rows * seatsPerRow);
        }
    }

    public record SeatView(UUID id, String section, String row, int number, String label, String status) {
    }

    /** A category after an edit, with the event whose cached list is now stale. */
    public record EditedCategory(Category category, UUID eventId) {
    }

    /** Tickets of a category that are held or sold, which is what a smaller total may not cut into. */
    public record Committed(long held, long sold) {
    }

    /** Tickets of one category in each state, summed from the hold table. */
    public record Summary(UUID id, String name, int total, int available, long held, long sold, String kind) {
    }

    /** What is left to sell, for a ticket_category aliased c. A reserved category counts its free seats. */
    private static final String AVAILABLE_NOW = """
            CASE WHEN c.kind = 'RESERVED'
                 THEN (SELECT count(*)::int FROM seat s WHERE s.category_id = c.id AND s.status = 'AVAILABLE')
                 ELSE c.available END AS available""";

    private static final String CATEGORY_COLUMNS = "c.id, c.name, c.total, " + AVAILABLE_NOW + ", c.price, c.kind";

    // RETURNING is a plain string on purpose: a text block drops a space at the end of its last line, which glued the
    // word to the first column. Package visible so a test without a database can read the statement.
    static final String UPDATE_CATEGORY = """
            UPDATE ticket_category c
            SET name = COALESCE(CAST(:name AS text), name),
                price = COALESCE(CAST(:price AS bigint), price),
                total = COALESCE(CAST(:total AS integer), total),
                available = available + (COALESCE(CAST(:total AS integer), total) - total)
            WHERE id = :id AND available + (COALESCE(CAST(:total AS integer), total) - total) >= 0
              AND (kind = 'GENERAL' OR COALESCE(CAST(:total AS integer), total) = total)
            """ + "RETURNING " + CATEGORY_COLUMNS + ", c.event_id";

    private static final String EVENT_COLUMNS =
            "SELECT id, name, created_at, venue, city, starts_at, description FROM event";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public CatalogRepository(JdbcClient jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    public EventListing createEvent(String name) {
        return createEvent(name, new Details(null, null, null, null));
    }

    public EventListing createEvent(String name, Details details) {
        return jdbc.sql("""
                        INSERT INTO event (name, venue, city, starts_at, description)
                        VALUES (:name, :venue, :city, :startsAt, :description)
                        RETURNING id, name, created_at, venue, city, starts_at, description
                        """)
                .param("name", name)
                .param("venue", details.venue(), Types.VARCHAR)
                .param("city", details.city(), Types.VARCHAR)
                .param("startsAt", toOffset(details.startsAt()), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("description", details.description(), Types.VARCHAR)
                .query(CatalogRepository::mapListing)
                .single();
    }

    public boolean eventExists(UUID eventId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM event WHERE id = :id)")
                .param("id", eventId)
                .query(Boolean.class)
                .single();
    }

    public List<EventListing> events() {
        return jdbc.sql(EVENT_COLUMNS + " ORDER BY created_at DESC, id DESC")
                .query(CatalogRepository::mapListing)
                .list();
    }

    public Optional<EventListing> event(UUID eventId) {
        return jdbc.sql(EVENT_COLUMNS + " WHERE id = :id")
                .param("id", eventId)
                .query(CatalogRepository::mapListing)
                .optional();
    }

    /** One statement, so a patch is all or nothing. Empty when the event does not exist. */
    public Optional<EventListing> updateEvent(UUID eventId, EventPatch patch) {
        return jdbc.sql("""
                        UPDATE event SET
                            name = CASE WHEN :setName THEN CAST(:name AS text) ELSE name END,
                            venue = CASE WHEN :setVenue THEN CAST(:venue AS text) ELSE venue END,
                            city = CASE WHEN :setCity THEN CAST(:city AS text) ELSE city END,
                            starts_at = CASE WHEN :setStartsAt THEN CAST(:startsAt AS timestamptz) ELSE starts_at END,
                            description = CASE WHEN :setDescription THEN CAST(:description AS text) ELSE description END
                        WHERE id = :id
                        RETURNING id, name, created_at, venue, city, starts_at, description
                        """)
                .param("id", eventId)
                .param("setName", patch.name() != null)
                .param("name", valueOf(patch.name()), Types.VARCHAR)
                .param("setVenue", patch.venue() != null)
                .param("venue", valueOf(patch.venue()), Types.VARCHAR)
                .param("setCity", patch.city() != null)
                .param("city", valueOf(patch.city()), Types.VARCHAR)
                .param("setStartsAt", patch.startsAt() != null)
                .param("startsAt", toOffset(valueOf(patch.startsAt())), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("setDescription", patch.description() != null)
                .param("description", valueOf(patch.description()), Types.VARCHAR)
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
                        RETURNING id, name, total, available, price, kind
                        """)
                .param("eventId", eventId)
                .param("name", name)
                .param("total", total)
                .param("price", price)
                .query(Category.class)
                .single();
    }

    /** A reserved category and all its seats in one transaction. Throws the same exceptions as createCategory. */
    public Category createReservedCategory(UUID eventId, String name, long price, Layout layout) {
        return tx.execute(status -> {
            Category category = jdbc.sql("""
                            INSERT INTO ticket_category (event_id, name, total, available, price, kind)
                            VALUES (:eventId, :name, :total, :total, :price, 'RESERVED')
                            RETURNING id, name, total, available, price, kind
                            """)
                    .param("eventId", eventId)
                    .param("name", name)
                    .param("total", layout.seats())
                    .param("price", price)
                    .query(Category.class)
                    .single();
            // Row labels run A to Z, then AA, AB and on. See the seat table for what rank means.
            jdbc.sql("""
                            INSERT INTO seat (category_id, section, row_label, number, rank)
                            SELECT :categoryId, :section,
                                   CASE WHEN r <= 26 THEN chr(64 + r)
                                        ELSE chr(64 + (r - 1) / 26) || chr(65 + (r - 1) % 26) END,
                                   n, r * 10000 + abs(2 * n - (CAST(:perRow AS integer) + 1))
                            FROM generate_series(1, CAST(:rows AS integer)) r
                            CROSS JOIN generate_series(1, CAST(:perRow AS integer)) n
                            WHERE (r - 1) * CAST(:perRow AS integer) + n <= CAST(:seats AS integer)
                            """)
                    .param("categoryId", category.id())
                    .param("section", layout.section())
                    .param("rows", layout.rows())
                    .param("perRow", layout.seatsPerRow())
                    .param("seats", layout.seats())
                    .update();
            return category;
        });
    }

    /** Every seat of a reserved category, row by row from the stage. Empty when the event has no such category. */
    public Optional<List<SeatView>> seatMap(UUID eventId, UUID categoryId) {
        boolean reserved = jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM ticket_category
                                       WHERE id = :id AND event_id = :eventId AND kind = 'RESERVED')
                        """)
                .param("id", categoryId)
                .param("eventId", eventId)
                .query(Boolean.class)
                .single();
        if (!reserved) {
            return Optional.empty();
        }
        return Optional.of(jdbc.sql("""
                        SELECT id, section, row_label, number, status FROM seat
                        WHERE category_id = :id ORDER BY section, rank / 10000, number
                        """)
                .param("id", categoryId)
                .query((rs, row) -> new SeatView(rs.getObject("id", UUID.class), rs.getString("section"),
                        rs.getString("row_label"), rs.getInt("number"),
                        SeatLabel.of(rs.getString("section"), rs.getString("row_label"), rs.getInt("number")),
                        rs.getString("status")))
                .list());
    }

    /**
     * One statement, so a new total moves available by the same amount and is refused when that would put available
     * below zero. Empty when the category does not exist, the new total would cut into held or sold tickets, or it
     * would change the total of a reserved category, which is its number of seats. A null argument leaves that
     * column as it is.
     *
     * @throws org.springframework.dao.DuplicateKeyException for a name another category of the event already has
     */
    public Optional<EditedCategory> updateCategory(UUID categoryId, String name, Long price, Integer total) {
        return jdbc.sql(UPDATE_CATEGORY)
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
        return jdbc.sql("SELECT " + CATEGORY_COLUMNS
                        + " FROM ticket_category c WHERE c.event_id = :eventId ORDER BY c.name")
                .param("eventId", eventId)
                .query(Category.class)
                .list();
    }

    /** One statement, so available, held and sold of a category come from the same snapshot. */
    public List<Summary> summaryOf(UUID eventId) {
        return jdbc.sql("SELECT c.id, c.name, c.total, c.kind, " + AVAILABLE_NOW + ", " + """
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

    public Optional<UUID> eventOfCategory(UUID categoryId) {
        return jdbc.sql("SELECT event_id FROM ticket_category WHERE id = :id")
                .param("id", categoryId)
                .query(UUID.class)
                .optional();
    }

    public Optional<Category> category(UUID categoryId) {
        return jdbc.sql("SELECT " + CATEGORY_COLUMNS + " FROM ticket_category c WHERE c.id = :id")
                .param("id", categoryId)
                .query(Category.class)
                .optional();
    }

    private static EventListing mapListing(ResultSet rs, int row) throws SQLException {
        OffsetDateTime startsAt = rs.getObject("starts_at", OffsetDateTime.class);
        return new EventListing(rs.getObject("id", UUID.class), rs.getString("name"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(), rs.getString("venue"),
                rs.getString("city"), startsAt == null ? null : startsAt.toInstant(), rs.getString("description"));
    }

    private static <T> T valueOf(Change<T> change) {
        return change == null ? null : change.value();
    }

    /** The driver binds timestamptz from an offset date time, not from an Instant. */
    private static OffsetDateTime toOffset(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private static EditedCategory mapEdited(ResultSet rs, int row) throws SQLException {
        return new EditedCategory(
                new Category(rs.getObject("id", UUID.class), rs.getString("name"), rs.getInt("total"),
                        rs.getInt("available"), rs.getLong("price"), rs.getString("kind")),
                rs.getObject("event_id", UUID.class));
    }
}
