package io.github.felixsimbolon.rebut.inventory.hold;

import io.github.felixsimbolon.rebut.inventory.InventoryProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The only thing that gives back tickets nobody paid for. It keeps no state of its own,
 * so after a crash the next run finds every overdue hold in the table.
 */
@Component
public class HoldSweeper {

    private record Expired(UUID categoryId, int quantity) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Holds holds;
    private final int batchSize;

    public HoldSweeper(JdbcClient jdbc, TransactionTemplate tx, Clock clock, Holds holds, InventoryProperties properties) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.clock = clock;
        this.holds = holds;
        this.batchSize = properties.sweeper().batchSize();
    }

    /** Sweeps until a batch comes back short, so a backlog clears in one call. Returns the number expired. */
    public int sweepAll() {
        int total = 0;
        int swept;
        do {
            swept = sweepOnce();
            total += swept;
        } while (swept == batchSize);
        return total;
    }

    public int sweepOnce() {
        return tx.execute(status -> {
            Instant now = clock.instant();
            // SKIP LOCKED: parallel sweepers take different rows, and a hold being confirmed right now is left alone.
            List<Expired> expired = jdbc.sql("""
                            WITH due AS (
                                SELECT id FROM hold
                                WHERE status = 'HELD' AND expires_at <= :now
                                ORDER BY expires_at
                                LIMIT :batchSize
                                FOR UPDATE SKIP LOCKED
                            )
                            UPDATE hold h SET status = 'EXPIRED', updated_at = :now
                            FROM due WHERE h.id = due.id
                            RETURNING h.category_id, h.quantity
                            """)
                    .param("now", Holds.utc(now))
                    .param("batchSize", batchSize)
                    .query((rs, row) -> new Expired(rs.getObject("category_id", UUID.class), rs.getInt("quantity")))
                    .list();

            // One update per category, in id order so two sweepers never wait on each other in a cycle.
            Map<UUID, Integer> perCategory = new TreeMap<>();
            expired.forEach(e -> perCategory.merge(e.categoryId(), e.quantity(), Integer::sum));
            perCategory.forEach(holds::giveBack);
            return expired.size();
        });
    }
}
