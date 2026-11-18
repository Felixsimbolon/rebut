package io.github.felixsimbolon.rebut.demo.rush;

import io.github.felixsimbolon.rebut.demo.Prometheus;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/** Everything one rush has done so far. The driver writes it, the stream reads it. */
public final class RushRun {

    public enum State {
        RUNNING, FINISHED, STOPPED
    }

    public record CategoryRef(UUID id, String name, int total) {
    }

    public final String id;
    public final UUID eventId;
    public final RushRequest request;
    public final List<CategoryRef> categories;
    public final Instant startedAt = Instant.now();
    public final Phases phases;
    /** POST /orders answers for the buyers and for the bots, kept apart. */
    public final Tally buyerOrders = new Tally();
    public final Tally botOrders = new Tally();
    public final AtomicInteger soldOutInQueue = new AtomicInteger();
    public final Map<UUID, OrderRecord> orders = new ConcurrentHashMap<>();

    private volatile State state = State.RUNNING;
    private volatile Instant endedAt;
    private volatile ExecutorService workers;
    private volatile Prometheus gatewayAtStart;

    RushRun(String id, UUID eventId, RushRequest request, List<CategoryRef> categories) {
        this.id = id;
        this.eventId = eventId;
        this.request = request;
        this.categories = categories;
        this.phases = new Phases(request.buyers());
    }

    public State state() {
        return state;
    }

    public boolean active() {
        return state == State.RUNNING;
    }

    /** Null while the rush runs. */
    public Instant endedAt() {
        return endedAt;
    }

    /** The gateway's counters when the rush began, so the page can show what this rush added. Null if unreadable then. */
    public Prometheus gatewayAtStart() {
        return gatewayAtStart;
    }

    void gatewayAtStart(Prometheus metrics) {
        gatewayAtStart = metrics;
    }

    void workers(ExecutorService pool) {
        workers = pool;
    }

    void finish(State end) {
        if (endedAt == null) {
            endedAt = Instant.now();
            state = end;
        }
    }

    /** Stops every buyer and bot; orders already placed stay and are followed by the tracker. */
    void cancel() {
        finish(State.STOPPED);
        ExecutorService pool = workers;
        if (pool != null) {
            pool.shutdownNow();
        }
    }

    /** Tickets the driver saw confirmed: the sum of the quantities of its CONFIRMED orders. */
    public long confirmedTickets() {
        return orders.values().stream().filter(o -> "CONFIRMED".equals(o.status())).mapToLong(o -> o.quantity).sum();
    }

    public Map<String, Long> ordersByStatus() {
        Map<String, Long> counts = new TreeMap<>();
        for (OrderRecord order : orders.values()) {
            counts.merge(order.status(), 1L, Long::sum);
        }
        return counts;
    }
}
