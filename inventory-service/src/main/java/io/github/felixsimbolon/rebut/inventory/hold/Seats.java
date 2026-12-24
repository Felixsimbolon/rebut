package io.github.felixsimbolon.rebut.inventory.hold;

import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected.Reason;
import io.github.felixsimbolon.rebut.inventory.catalog.SeatLabel;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.SavepointManager;

/**
 * The seat rows of reserved categories. Every method runs in the caller's transaction.
 *
 * <p>A transaction only ever waits for seat locks in one statement that takes them in id order, holding no other seat
 * lock. So two transactions that want overlapping seats queue up behind each other and cannot deadlock.
 */
@Component
class Seats {

    record FreeSeat(UUID id, String section, String row, int number, int rank) {
    }

    private final JdbcClient jdbc;

    Seats(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Takes all the named seats or none. Returns null when taken, otherwise why not. */
    Reason takeExact(UUID holdId, UUID categoryId, List<UUID> seatIds) {
        List<String> statuses = jdbc.sql("""
                        SELECT status FROM seat WHERE category_id = :categoryId AND id IN (:ids)
                        ORDER BY id FOR UPDATE
                        """)
                .param("categoryId", categoryId)
                .param("ids", seatIds)
                .query(String.class)
                .list();
        if (statuses.size() != seatIds.size()) {
            return Reason.INVALID_SEATS;
        }
        if (!statuses.stream().allMatch("AVAILABLE"::equals)) {
            return Reason.SEATS_TAKEN;
        }
        take(holdId, seatIds);
        return null;
    }

    /**
     * Takes the best free seats, skipping any that another buyer is locking right now, so buyers asking at the same
     * moment spread over the venue instead of queueing for the same seats. Returns null when taken, otherwise why
     * not. Only seats that are about to be taken are locked: locking more would hide free seats from other buyers,
     * who would then be told there are none.
     */
    Reason takeBest(UUID holdId, UUID categoryId, int quantity, boolean together, SavepointManager savepoints) {
        while (true) {
            if (!together) {
                List<UUID> ids = lockBestUnlocked(categoryId, quantity, savepoints);
                if (ids.size() == quantity) {
                    take(holdId, ids);
                    return null;
                }
            }
            List<FreeSeat> free = freeSeats(categoryId);
            if (free.size() < quantity) {
                return Reason.SOLD_OUT;
            }
            List<List<UUID>> choices = together
                    ? runs(free, quantity)
                    : List.of(free.stream().limit(quantity).map(FreeSeat::id).toList());
            if (choices.isEmpty()) {
                return Reason.NO_ADJACENT_SEATS;
            }
            Set<UUID> busy = new HashSet<>();
            for (List<UUID> choice : choices) {
                if (together && Collections.disjoint(choice, busy)) {
                    List<UUID> locked = lockOrNone(choice, "FOR UPDATE SKIP LOCKED", savepoints);
                    if (locked.size() == quantity) {
                        take(holdId, choice);
                        return null;
                    }
                    choice.stream().filter(id -> !locked.contains(id)).forEach(busy::add);
                }
            }
            // Every choice has a seat another buyer is taking now. Wait for the best one, then look again.
            if (lockOrNone(choices.getFirst(), "FOR UPDATE", savepoints).size() == quantity) {
                take(holdId, choices.getFirst());
                return null;
            }
        }
    }

    /**
     * Every set of quantity seats with consecutive numbers in one row, best first: the lowest sum of ranks, which is
     * the row nearest the stage and then the set nearest the middle of it.
     */
    static List<List<UUID>> runs(List<FreeSeat> free, int quantity) {
        record Run(long rank, List<UUID> ids) {
        }
        List<FreeSeat> byPlace = new ArrayList<>(free);
        byPlace.sort(Comparator.comparing(FreeSeat::section).thenComparing(FreeSeat::row)
                .thenComparingInt(FreeSeat::number));
        List<Run> runs = new ArrayList<>();
        for (int first = 0; first + quantity <= byPlace.size(); first++) {
            FreeSeat start = byPlace.get(first);
            FreeSeat end = byPlace.get(first + quantity - 1);
            // Numbers are unique in a row and sorted, so this difference means none is missing in between.
            if (start.section().equals(end.section()) && start.row().equals(end.row())
                    && end.number() - start.number() == quantity - 1) {
                List<FreeSeat> seats = byPlace.subList(first, first + quantity);
                runs.add(new Run(seats.stream().mapToLong(FreeSeat::rank).sum(),
                        seats.stream().map(FreeSeat::id).toList()));
            }
        }
        runs.sort(Comparator.comparingLong(Run::rank));
        return runs.stream().map(Run::ids).toList();
    }

    void sell(UUID holdId) {
        jdbc.sql("""
                        UPDATE seat SET status = 'SOLD'
                        WHERE id IN (SELECT id FROM seat WHERE hold_id = :holdId ORDER BY id FOR UPDATE)
                        """)
                .param("holdId", holdId)
                .update();
    }

    void free(Collection<UUID> holdIds) {
        if (holdIds.isEmpty()) {
            return;
        }
        jdbc.sql("""
                        UPDATE seat SET status = 'AVAILABLE', hold_id = NULL
                        WHERE id IN (SELECT id FROM seat WHERE hold_id IN (:holdIds) ORDER BY id FOR UPDATE)
                        """)
                .param("holdIds", holdIds)
                .update();
    }

    List<String> labelsOfOrder(UUID orderId) {
        return jdbc.sql("""
                        SELECT s.section, s.row_label, s.number FROM seat s JOIN hold h ON h.id = s.hold_id
                        WHERE h.order_id = :orderId ORDER BY s.section, s.rank / 10000, s.number
                        """)
                .param("orderId", orderId)
                .query((rs, row) -> SeatLabel.of(rs.getString("section"), rs.getString("row_label"), rs.getInt("number")))
                .list();
    }

    private List<FreeSeat> freeSeats(UUID categoryId) {
        return jdbc.sql("""
                        SELECT id, section, row_label, number, rank FROM seat
                        WHERE category_id = :categoryId AND status = 'AVAILABLE' ORDER BY rank, number
                        """)
                .param("categoryId", categoryId)
                .query((rs, row) -> new FreeSeat(rs.getObject("id", UUID.class), rs.getString("section"),
                        rs.getString("row_label"), rs.getInt("number"), rs.getInt("rank")))
                .list();
    }

    private List<UUID> lockBestUnlocked(UUID categoryId, int quantity, SavepointManager savepoints) {
        return allOrNone(quantity, savepoints, () -> jdbc.sql("""
                        SELECT id FROM seat WHERE category_id = :categoryId AND status = 'AVAILABLE'
                        ORDER BY rank, number LIMIT :quantity FOR UPDATE SKIP LOCKED
                        """)
                .param("categoryId", categoryId)
                .param("quantity", quantity)
                .query(UUID.class)
                .list());
    }

    private List<UUID> lockOrNone(List<UUID> ids, String lock, SavepointManager savepoints) {
        return allOrNone(ids.size(), savepoints, () -> jdbc
                .sql("SELECT id FROM seat WHERE id IN (:ids) AND status = 'AVAILABLE' ORDER BY id " + lock)
                .param("ids", ids)
                .query(UUID.class)
                .list());
    }

    /** Returns what the query locked, and releases those locks again when it is fewer than wanted. */
    private static List<UUID> allOrNone(int wanted, SavepointManager savepoints, Supplier<List<UUID>> query) {
        Object savepoint = savepoints.createSavepoint();
        List<UUID> locked = query.get();
        if (locked.size() < wanted) {
            savepoints.rollbackToSavepoint(savepoint);
        }
        savepoints.releaseSavepoint(savepoint);
        return locked;
    }

    private void take(UUID holdId, List<UUID> seatIds) {
        int taken = jdbc.sql("""
                        UPDATE seat SET status = 'HELD', hold_id = :holdId
                        WHERE id IN (:ids) AND status = 'AVAILABLE'
                        """)
                .param("holdId", holdId)
                .param("ids", seatIds)
                .update();
        if (taken != seatIds.size()) {
            throw new IllegalStateException("Locked " + seatIds.size() + " free seats but took " + taken);
        }
    }
}
