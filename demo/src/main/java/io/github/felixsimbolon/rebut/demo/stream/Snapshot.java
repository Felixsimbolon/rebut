package io.github.felixsimbolon.rebut.demo.stream;

import io.github.felixsimbolon.rebut.demo.Backend.CategoryView;
import io.github.felixsimbolon.rebut.demo.Backend.RoomView;
import io.github.felixsimbolon.rebut.demo.promise.Promises.Promise;
import io.github.felixsimbolon.rebut.demo.rush.EventLog;
import io.github.felixsimbolon.rebut.demo.rush.Latency;
import io.github.felixsimbolon.rebut.demo.rush.Tally;
import java.util.List;
import java.util.Map;

/** What the page receives about twice a second. */
public record Snapshot(long at, RushView rush, Source<List<CategoryView>> inventory, BuyersView buyers, OrdersView orders,
        Source<RoomView> room, GatewayView gateway, Source<List<ServiceView>> services, List<EventLog.Entry> events,
        List<Promise> promises, LatencyView latency, Source<List<StandSeats>> seats) {

    /** The seats of one stand with numbered seats, as {@link io.github.felixsimbolon.rebut.demo.Backend#seatStates}. */
    public record StandSeats(String categoryId, String states) {
    }

    /**
     * {@code status} is ok, none (nothing to show yet) or unavailable (the source did not answer); the page shows the
     * reason instead of data in the last case.
     */
    public record Source<T>(String status, T data, String reason) {

        static <T> Source<T> ok(T data) {
            return new Source<>("ok", data, null);
        }

        static <T> Source<T> none() {
            return new Source<>("none", null, null);
        }

        static <T> Source<T> unavailable(String reason) {
            return new Source<>("unavailable", null, reason);
        }
    }

    /** {@code state} is idle, running, finished or stopped. */
    public record RushView(String state, String id, String eventId, int buyers, int tickets, int bots, boolean waitingRoom,
            int admitRate, long startedAt, Long endedAt) {
    }

    public record BuyersView(Map<String, Integer> phases, int total) {
    }

    /** The simulated buyers and bots only; the visitor panel's orders are in {@code visitor}. */
    public record OrdersView(Map<String, Long> byStatus, int soldOutInQueue, long confirmedTickets, int tracked,
            VisitorOrdersView visitor) {
    }

    /** Orders placed through the Buy it yourself panel, counted apart from the simulated buyers. */
    public record VisitorOrdersView(Map<String, Long> byStatus, long confirmedTickets, int tracked) {
    }

    /** The page's own counts of POST /orders answers, buyers, bots and the visitor apart, and what the gateway's metrics added. */
    public record GatewayView(Tally.View buyerOrders, Tally.View botOrders, Tally.View visitorOrders,
            Source<GatewayMetrics> metrics) {
    }

    /** How long the simulated buyers' and bots' POST /orders requests took to be answered, in milliseconds. */
    public record LatencyView(Latency.View buyers, Latency.View bots) {
    }

    /** Counters of the gateway since the rush began, or since it started when the rush's start was not readable. */
    public record GatewayMetrics(long rateLimited, long tokenRefused, long joined, long admitted, boolean sinceRushStart) {
    }

    /** {@code state} is Docker's (running, exited, missing), null if the page may not control the service. */
    public record ServiceView(String name, String state, boolean controllable, Boolean responding, Map<String, Long> numbers) {
    }
}
