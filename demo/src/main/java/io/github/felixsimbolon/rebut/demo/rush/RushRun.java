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
    /** How long those POST /orders answers took, for the buyers and for the bots; the visitor's are not measured. */
    public final Latency buyerLatency = new Latency();
    public final Latency botLatency = new Latency();
    /** POST /orders answers for the visitor's own orders, kept apart from the buyers and the bots. */
    public final Tally visitorOrders = new Tally();
    public final AtomicInteger soldOutInQueue = new AtomicInteger();
    public final Map<UUID, OrderRecord> orders = new ConcurrentHashMap<>();

    private volatile State state = State.RUNNING;
    private volatile Instant endedAt;
    private volatile ExecutorService workers;
    private volatile Prometheus gatewayAtStart;
    private volatile Instant lastVisitorOrderAt;

    public RushRun(String id, UUID eventId, RushRequest request, List<CategoryRef> categories) {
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

    /** Adds an order placed through the visitor panel. A repeat of the same id keeps the record already there. */
    public OrderRecord addVisitorOrder(OrderRecord order) {
        OrderRecord kept = orders.putIfAbsent(order.id, order);
        lastVisitorOrderAt = Instant.now();
        return kept == null ? order : kept;
    }

    /**
     * When the hold clock of promise 2 starts: the end of the rush, or a later visitor order. Tickets held for an order
     * placed after the rush ended live a full hold time from that order, not from the end of the rush.
     */
    public Instant holdClockStart() {
        Instant ended = endedAt;
        Instant visitor = lastVisitorOrderAt;
        return ended == null || visitor == null || visitor.isBefore(ended) ? ended : visitor;
    }

    /** Tickets the driver saw confirmed: the sum of the quantities of its CONFIRMED orders, the visitor's included. */
    public long confirmedTickets() {
        return confirmed(true);
    }

    /** The same for the simulated buyers and bots only. */
    public long simulatedConfirmedTickets() {
        return confirmed(false);
    }

    /** The same for orders placed through the visitor panel only. */
    public long visitorConfirmedTickets() {
        return orders.values().stream().filter(o -> o.visitor && "CONFIRMED".equals(o.status())).mapToLong(o -> o.quantity).sum();
    }

    private long confirmed(boolean withVisitor) {
        return orders.values().stream().filter(o -> withVisitor || !o.visitor).filter(o -> "CONFIRMED".equals(o.status()))
                .mapToLong(o -> o.quantity).sum();
    }

    /** The simulated buyers' and bots' orders by status. */
    public Map<String, Long> ordersByStatus() {
        return countByStatus(false);
    }

    /** The visitor's orders by status. */
    public Map<String, Long> visitorOrdersByStatus() {
        return countByStatus(true);
    }

    private Map<String, Long> countByStatus(boolean visitor) {
        Map<String, Long> counts = new TreeMap<>();
        for (OrderRecord order : orders.values()) {
            if (order.visitor == visitor) {
                counts.merge(order.status(), 1L, Long::sum);
            }
        }
        return counts;
    }
}
