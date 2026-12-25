package io.github.felixsimbolon.rebut.e2e;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Read-only checks straight against the service databases, as the Postgres superuser. */
final class Db {

    record OrderRow(UUID id, String buyerId, String idempotencyKey, int quantity, String status, String failureReason) {
    }

    record HoldRow(UUID orderId, int quantity, String status) {
    }

    /** Inventory counters of one category, read in a single statement so they come from one snapshot. */
    record Counters(int total, int available, long held, long confirmed) {
    }

    /**
     * One reserved category's seats, read in a single statement. {@code unowned} counts HELD or SOLD seats whose hold
     * is not a live or confirmed hold of the category, and {@code shortHolds} counts such holds that do not have as
     * many seats as their quantity.
     */
    record SeatState(long seats, long available, long held, long sold, long unowned, long shortHolds) {
    }

    /**
     * One ticket with what the ownership history and the listings say about it: {@code lastOwner} is who the newest
     * history row gave it to, {@code liveListings} how many listings have it on sale or reserved.
     */
    record TicketRow(UUID orderId, String status, String owner, String lastOwner, long liveListings) {
    }

    /** One resale purchase; {@code moves} is how often its purchase id appears in the ownership history. */
    record ResaleRow(UUID id, String status, long amount, String seller, String buyer, long moves) {
    }

    private Db() {
    }

    static List<TicketRow> tickets(UUID categoryId) {
        return order("""
                SELECT t.order_id, t.status, t.owner_id,
                       (SELECT x.to_owner FROM ticket_transfer x WHERE x.ticket_id = t.id
                        ORDER BY x.created_at DESC LIMIT 1),
                       (SELECT count(*) FROM listing l WHERE l.ticket_id = t.id AND l.status IN ('LISTED', 'RESERVED'))
                FROM ticket t WHERE t.category_id = ?
                """, categoryId, rs -> {
            List<TicketRow> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(new TicketRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getLong(5)));
            }
            return rows;
        });
    }

    static List<ResaleRow> resales(UUID categoryId) {
        return order("""
                SELECT p.id, p.status, p.amount, l.seller_id, p.buyer_id,
                       (SELECT count(*) FROM ticket_transfer x WHERE x.purchase_id = p.id)
                FROM resale_purchase p JOIN listing l ON l.id = p.listing_id JOIN ticket t ON t.id = l.ticket_id
                WHERE t.category_id = ?
                """, categoryId, rs -> {
            List<ResaleRow> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(new ResaleRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3), rs.getString(4),
                        rs.getString(5), rs.getLong(6)));
            }
            return rows;
        });
    }

    /** True when Order moved the ticket of this purchase before Payment recorded the seller's payout. */
    static boolean movedBeforePayout(UUID resaleId) {
        var moved = query("order_db", "SELECT created_at FROM ticket_transfer WHERE purchase_id = ?", rs ->
                rs.next() ? rs.getTimestamp(1).toInstant() : null, resaleId);
        var paid = query("payment_db", "SELECT created_at FROM payouts WHERE reference_id = ?", rs ->
                rs.next() ? rs.getTimestamp(1).toInstant() : null, resaleId);
        return moved != null && paid != null && !moved.isAfter(paid);
    }

    static Counters counters(UUID categoryId) {
        return inventory("""
                SELECT c.total,
                       CASE c.kind WHEN 'RESERVED'
                           THEN (SELECT count(*) FROM seat s WHERE s.category_id = c.id AND s.status = 'AVAILABLE')
                           ELSE c.available END,
                       COALESCE(SUM(h.quantity) FILTER (WHERE h.status = 'HELD'), 0),
                       COALESCE(SUM(h.quantity) FILTER (WHERE h.status = 'CONFIRMED'), 0)
                FROM ticket_category c LEFT JOIN hold h ON h.category_id = c.id
                WHERE c.id = ?
                GROUP BY c.id
                """, categoryId, rs -> {
            if (!rs.next()) {
                throw new AssertionError("Category " + categoryId + " not found in inventory_db");
            }
            return new Counters(rs.getInt(1), rs.getInt(2), rs.getLong(3), rs.getLong(4));
        });
    }

    /** Empty for a general category, which has no seats. */
    static Optional<SeatState> seatState(UUID categoryId) {
        return inventory("""
                SELECT c.kind,
                       (SELECT count(*) FROM seat s WHERE s.category_id = c.id),
                       (SELECT count(*) FROM seat s WHERE s.category_id = c.id AND s.status = 'AVAILABLE'),
                       (SELECT count(*) FROM seat s WHERE s.category_id = c.id AND s.status = 'HELD'),
                       (SELECT count(*) FROM seat s WHERE s.category_id = c.id AND s.status = 'SOLD'),
                       (SELECT count(*) FROM seat s
                         LEFT JOIN hold h ON h.id = s.hold_id AND h.category_id = s.category_id
                              AND h.status = CASE s.status WHEN 'HELD' THEN 'HELD' ELSE 'CONFIRMED' END
                         WHERE s.category_id = c.id AND s.status <> 'AVAILABLE' AND h.id IS NULL),
                       (SELECT count(*) FROM hold h WHERE h.category_id = c.id AND h.status IN ('HELD', 'CONFIRMED')
                              AND h.quantity <> (SELECT count(*) FROM seat s WHERE s.hold_id = h.id))
                FROM ticket_category c WHERE c.id = ?
                """, categoryId, rs -> {
            if (!rs.next() || !rs.getString(1).equals("RESERVED")) {
                return Optional.empty();
            }
            return Optional.of(new SeatState(rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getLong(6),
                    rs.getLong(7)));
        });
    }

    static Map<String, Long> orderCountsByStatus(UUID categoryId) {
        return order("SELECT status, count(*) FROM orders WHERE category_id = ? GROUP BY status", categoryId, rs -> {
            Map<String, Long> counts = new HashMap<>();
            while (rs.next()) {
                counts.put(rs.getString(1), rs.getLong(2));
            }
            return counts;
        });
    }

    static List<OrderRow> orders(UUID categoryId) {
        return order("""
                SELECT id, buyer_id, idempotency_key, quantity, status, failure_reason
                FROM orders WHERE category_id = ?
                """, categoryId, rs -> {
            List<OrderRow> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(new OrderRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getInt(4), rs.getString(5), rs.getString(6)));
            }
            return rows;
        });
    }

    static long distinctBuyerKeyPairs(UUID categoryId) {
        return order("SELECT count(DISTINCT (buyer_id, idempotency_key)) FROM orders WHERE category_id = ?",
                categoryId, rs -> {
                    rs.next();
                    return rs.getLong(1);
                });
    }

    static List<HoldRow> holds(UUID categoryId) {
        return inventory("SELECT order_id, quantity, status FROM hold WHERE category_id = ?", categoryId, rs -> {
            List<HoldRow> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(new HoldRow(rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3)));
            }
            return rows;
        });
    }

    static Optional<HoldRow> holdOfOrder(UUID orderId) {
        return inventory("SELECT order_id, quantity, status FROM hold WHERE order_id = ?", orderId, rs ->
                rs.next()
                        ? Optional.of(new HoldRow(rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3)))
                        : Optional.empty());
    }

    static OrderRow orderRow(UUID orderId) {
        return order("""
                SELECT id, buyer_id, idempotency_key, quantity, status, failure_reason
                FROM orders WHERE id = ?
                """, orderId, rs -> {
            if (!rs.next()) {
                throw new AssertionError("Order " + orderId + " not found in order_db");
            }
            return new OrderRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                    rs.getInt(4), rs.getString(5), rs.getString(6));
        });
    }

    /** Payment status by order id, for every order that has a payment. */
    static Map<UUID, String> paymentStatuses() {
        return query("payment_db", "SELECT order_id, status FROM payments", rs -> {
            Map<UUID, String> statuses = new HashMap<>();
            while (rs.next()) {
                statuses.put(rs.getObject(1, UUID.class), rs.getString(2));
            }
            return statuses;
        });
    }

    static long countOrdersByBuyerKey(String buyerId, String key) {
        return count("order_db", "SELECT count(*) FROM orders WHERE buyer_id = ? AND idempotency_key = ?", buyerId, key);
    }

    static long countOrdersByBuyer(String buyerId) {
        return count("order_db", "SELECT count(*) FROM orders WHERE buyer_id = ?", buyerId);
    }

    /** The notification kinds recorded for each of the given orders; an order with none is left out. */
    static Map<UUID, Set<String>> notificationKinds(Collection<UUID> orderIds) {
        String url = "jdbc:postgresql://localhost:5432/notification_db";
        try (Connection connection = DriverManager.getConnection(url, "postgres", "postgres");
                PreparedStatement statement = connection.prepareStatement(
                        "SELECT order_id, kind FROM notifications WHERE order_id = ANY (?)")) {
            statement.setArray(1, connection.createArrayOf("uuid", orderIds.toArray()));
            try (ResultSet rs = statement.executeQuery()) {
                Map<UUID, Set<String>> kinds = new HashMap<>();
                while (rs.next()) {
                    kinds.computeIfAbsent(rs.getObject(1, UUID.class), id -> new TreeSet<>()).add(rs.getString(2));
                }
                return kinds;
            }
        } catch (SQLException e) {
            throw new AssertionError("Query against notification_db failed", e);
        }
    }

    private interface Reader<T> {
        T read(ResultSet rs) throws SQLException;
    }

    private static <T> T inventory(String sql, Object parameter, Reader<T> reader) {
        return query("inventory_db", sql, reader, parameter);
    }

    private static <T> T order(String sql, Object parameter, Reader<T> reader) {
        return query("order_db", sql, reader, parameter);
    }

    private static long count(String database, String sql, Object... parameters) {
        return query(database, sql, rs -> {
            rs.next();
            return rs.getLong(1);
        }, parameters);
    }

    private static <T> T query(String database, String sql, Reader<T> reader, Object... parameters) {
        String url = "jdbc:postgresql://localhost:5432/" + database;
        try (Connection connection = DriverManager.getConnection(url, "postgres", "postgres");
                PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            try (ResultSet rs = statement.executeQuery()) {
                return reader.read(rs);
            }
        } catch (SQLException e) {
            throw new AssertionError("Query against " + database + " failed: " + sql, e);
        }
    }
}
