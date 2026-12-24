package io.github.felixsimbolon.rebut.demo.rush;

import io.github.felixsimbolon.rebut.demo.Backend;
import io.github.felixsimbolon.rebut.demo.DemoProperties;
import io.github.felixsimbolon.rebut.demo.Upstream;
import io.github.felixsimbolon.rebut.demo.Upstream.Reply;
import io.github.felixsimbolon.rebut.demo.identity.SimTokens;
import io.github.felixsimbolon.rebut.demo.rush.RushRun.CategoryRef;
import io.github.felixsimbolon.rebut.demo.rush.RushRun.State;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Creates an event, optionally opens its room, and runs the buyers and bots. One rush at a time. */
@Component
public class RushDriver {

    /** A rush that is stuck for longer than this is cut off rather than left running forever. */
    private static final Duration LONGEST_RUSH = Duration.ofMinutes(30);
    /** Row length of a stand with numbered seats; the last row takes what is left. */
    private static final int SEATS_PER_ROW = 20;

    private final DemoProperties props;
    private final Backend backend;
    private final Upstream http;
    private final JsonMapper json;
    private final EventLog log;
    private final Buyers buyers;
    private final SimTokens tokens;

    private volatile RushRun current;

    public RushDriver(DemoProperties props, Backend backend, Upstream http, JsonMapper json, EventLog log,
            SimTokens tokens) {
        this.props = props;
        this.backend = backend;
        this.http = http;
        this.json = json;
        this.log = log;
        this.buyers = new Buyers(props, http, json, log, tokens);
        this.tokens = tokens;
    }

    /** The latest rush, running or over; null before the first. */
    public RushRun current() {
        return current;
    }

    /** Throws IllegalStateException when a rush is running and IOException when Inventory or the gateway fails. */
    public synchronized RushRun start(RushRequest asked) throws IOException, InterruptedException {
        RushRun running = current;
        if (running != null && running.active()) {
            throw new IllegalStateException("A rush is already running. Stop it first.");
        }
        RushRequest request = asked.resolved(props);
        String id = UUID.randomUUID().toString().substring(0, 8);
        UUID eventId = backend.createEvent("Demo " + id);
        List<CategoryRef> categories = new ArrayList<>();
        for (Stands.Stand stand : Stands.split(request.tickets())) {
            UUID categoryId = request.numberedSeats()
                    ? backend.createReservedCategory(eventId, stand.name(), stand.total(), stand.price(), SEATS_PER_ROW)
                    : backend.createCategory(eventId, stand.name(), stand.total(), stand.price());
            categories.add(new CategoryRef(categoryId, stand.name(), stand.total()));
        }
        RushRun run = new RushRun(id, eventId, request, List.copyOf(categories));
        try {
            run.gatewayAtStart(backend.metrics(props.managementUrl()));
        } catch (IOException e) {
            // The gateway counters then show totals since the gateway started, not what this rush added.
        }
        if (request.waitingRoom()) {
            backend.openRoom(eventId, request.admitRate());
            log.add("room", "Waiting room opened, letting in " + request.admitRate() + " buyers per second.");
        }
        current = run;
        log.add("rush", "Rush started: " + request.buyers() + " buyers, " + request.tickets() + " tickets in "
                + categories.size() + " stands, " + request.bots() + " bots, waiting room "
                + (request.waitingRoom() ? "on" : "off") + (request.numberedSeats() ? ", numbered seats" : "") + ".");
        Thread.ofVirtual().name("rush-" + id).start(() -> orchestrate(run));
        Thread.ofVirtual().name("tracker-" + id).start(() -> track(run));
        return run;
    }

    public synchronized boolean stop() {
        RushRun run = current;
        if (run == null || !run.active()) {
            return false;
        }
        run.cancel();
        log.add("rush", "Rush stopped. Orders already placed are followed until they settle.");
        return true;
    }

    private void orchestrate(RushRun run) {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            run.workers(pool);
            RushRequest request = run.request;
            prefetchTokens(run);
            for (int i = 0; i < request.buyers(); i++) {
                int index = i;
                pool.submit(() -> buyers.buyer(run, index, arrivalMillis(index, request)));
            }
            for (int i = 0; i < request.bots(); i++) {
                int index = i;
                pool.submit(() -> buyers.bot(run, index, props.botDuration()));
            }
            pool.shutdown();
            if (!pool.awaitTermination(LONGEST_RUSH.toSeconds(), TimeUnit.SECONDS)) {
                pool.shutdownNow();
                log.add("error", "The rush was cut off after " + LONGEST_RUSH.toMinutes() + " minutes.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            boolean wasRunning = run.active();
            run.finish(State.FINISHED);
            if (wasRunning) {
                log.add("rush", "Rush finished: every buyer is done or gave up.");
            }
            closeRoom(run);
        }
    }

    /** Minted in batches before the first arrival, so the rush does not start with one call to identity per buyer. */
    private void prefetchTokens(RushRun run) throws InterruptedException {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < run.request.buyers(); i++) {
            ids.add(Buyers.buyerId(run, i));
        }
        for (int i = 0; i < run.request.bots(); i++) {
            ids.add(Buyers.botId(run, i));
        }
        try {
            tokens.prefetch(ids);
        } catch (IOException e) {
            log.add("error", "Tokens for the simulated buyers could not be fetched ahead: " + e.getMessage());
        }
    }

    /** Spread over the ramp from the start of the first buyer; dividing the ramp by the buyers first would round 7 s over 5000 buyers down to 1 ms each. */
    static long arrivalMillis(int index, RushRequest request) {
        return index * request.rampSeconds() * 1000L / request.buyers();
    }

    private void closeRoom(RushRun run) {
        if (!run.request.waitingRoom()) {
            return;
        }
        try {
            backend.closeRoom(run.eventId);
            log.add("room", "Waiting room closed.");
        } catch (IOException e) {
            log.add("error", "The waiting room could not be closed: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Follows the orders whose buyer has gone (stopped, or gave up) until they settle, so the promises can still be
     * checked on them. An EXPIRED order that the bank charged is not settled: its refund is on the way.
     */
    private void track(RushRun run) {
        try {
            while (current == run) {
                Thread.sleep(2000);
                Instant ended = run.endedAt();
                if (ended != null && Instant.now().isAfter(ended.plus(props.holdDuration()).plus(props.holdMargin()).plus(Duration.ofMinutes(2)))) {
                    return;
                }
                List<OrderRecord> unsettled = unsettled(run);
                if (unsettled.isEmpty() && ended != null) {
                    return;
                }
                for (OrderRecord order : unsettled) {
                    Reply reply = http.get(props.gatewayUrl() + "/orders/" + order.id,
                            Map.of("Authorization", "Bearer " + tokens.token(order.buyerId)));
                    if (reply.status() == 200) {
                        order.update(json.readTree(reply.body()).path("status").asString());
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            log.add("error", "Following the orders of a stopped buyer failed: " + e.getMessage());
        }
    }

    private List<OrderRecord> unsettled(RushRun run) throws InterruptedException {
        List<OrderRecord> gone = run.orders.values().stream().filter(OrderRecord::buyerDone).toList();
        Map<String, String> charges = null;
        boolean chargesRead = false;
        List<OrderRecord> unsettled = new ArrayList<>();
        for (OrderRecord order : gone) {
            String status = order.status();
            if (OrderRecord.SETTLED.contains(status)) {
                continue;
            }
            if (status.equals("EXPIRED")) {
                if (!chargesRead) {
                    chargesRead = true;
                    try {
                        charges = backend.charges();
                    } catch (IOException e) {
                        // Unreadable: every EXPIRED order stays on the list until the bank answers.
                    }
                }
                String charge = charges == null ? "unreadable" : charges.get(order.id.toString());
                if (charges != null && (charge == null || "DECLINED".equals(charge))) {
                    continue;
                }
            }
            unsettled.add(order);
        }
        return unsettled;
    }
}
