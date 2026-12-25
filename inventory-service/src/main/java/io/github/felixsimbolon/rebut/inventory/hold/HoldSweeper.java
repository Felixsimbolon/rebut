package io.github.felixsimbolon.rebut.inventory.hold;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldExpired;
import io.github.felixsimbolon.rebut.inventory.InventoryProperties;
import io.github.felixsimbolon.rebut.messaging.Outbox;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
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

    private record Expired(UUID id, UUID orderId, UUID categoryId, int quantity) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Holds holds;
    private final Seats seats;
    private final Outbox outbox;
    private final int batchSize;
    private final Counter expiredHolds;
    private final Timer runTime;

    public HoldSweeper(JdbcClient jdbc, TransactionTemplate tx, Clock clock, Holds holds, Seats seats, Outbox outbox,
            InventoryProperties properties, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.clock = clock;
        this.holds = holds;
        this.seats = seats;
        this.outbox = outbox;
        this.batchSize = properties.sweeper().batchSize();
        this.expiredHolds = Counter.builder("inventory.holds.expired")
                .description("Holds the sweeper expired and gave back to sale")
                .register(metrics);
        this.runTime = Timer.builder("inventory.sweeper.run")
                .description("Time of one sweeper run, including every batch of a backlog")
                .register(metrics);
    }

    /** Sweeps until a batch comes back short, so a backlog clears in one call. Returns the number expired. */
    public int sweepAll() {
        return runTime.record(this::sweepBatches);
    }

    private int sweepBatches() {
        int total = 0;
        int swept;
        do {
            swept = sweepOnce();
            total += swept;
        } while (swept == batchSize);
        return total;
    }

    public int sweepOnce() {
        int expired = expireInTransaction();
        expiredHolds.increment(expired);
        return expired;
    }

    private int expireInTransaction() {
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
                            RETURNING h.id, h.order_id, h.category_id, h.quantity
                            """)
                    .param("now", Holds.utc(now))
                    .param("batchSize", batchSize)
                    .query((rs, row) -> new Expired(
                            rs.getObject("id", UUID.class),
                            rs.getObject("order_id", UUID.class),
                            rs.getObject("category_id", UUID.class),
                            rs.getInt("quantity")))
                    .list();

            // All seats in one statement, which locks them in id order.
            seats.free(expired.stream().map(Expired::id).toList());

            // One update per category, in id order so two sweepers never wait on each other in a cycle.
            Map<UUID, Integer> perCategory = new TreeMap<>();
            expired.forEach(e -> perCategory.merge(e.categoryId(), e.quantity(), Integer::sum));
            perCategory.forEach(holds::giveBack);

            for (Expired e : expired) {
                outbox.add(Topics.INVENTORY_EVENTS, InventoryEvent.class, new HoldExpired(UUID.randomUUID(), e.orderId()));
            }
            return expired.size();
        });
    }
}
