package io.github.felixsimbolon.rebut.e2e;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

    private Db() {
    }

    static Counters counters(UUID categoryId) {
        return inventory("""
                SELECT c.total, c.available,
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

    /** Orders whose payment is still in flight: being charged, being asked about, or being refunded. */
    static java.util.Set<UUID> ordersWithUnsettledPayment() {
        return query("payment_db", "SELECT order_id FROM payments WHERE status IN ('CHARGING', 'UNKNOWN', 'REFUND_PENDING')",
                rs -> {
                    java.util.Set<UUID> ids = new java.util.HashSet<>();
                    while (rs.next()) {
                        ids.add(rs.getObject(1, UUID.class));
                    }
                    return ids;
                });
    }

    static long countOrdersByBuyerKey(String buyerId, String key) {
        return count("order_db", "SELECT count(*) FROM orders WHERE buyer_id = ? AND idempotency_key = ?", buyerId, key);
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
