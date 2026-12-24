package io.github.felixsimbolon.rebut.demo.stream;

import io.github.felixsimbolon.rebut.demo.Backend;
import io.github.felixsimbolon.rebut.demo.Backend.CategoryView;
import io.github.felixsimbolon.rebut.demo.DemoProperties;
import io.github.felixsimbolon.rebut.demo.Prometheus;
import io.github.felixsimbolon.rebut.demo.docker.Containers;
import io.github.felixsimbolon.rebut.demo.promise.Promises;
import io.github.felixsimbolon.rebut.demo.promise.Promises.Promise;
import io.github.felixsimbolon.rebut.demo.rush.EventLog;
import io.github.felixsimbolon.rebut.demo.rush.Latency;
import io.github.felixsimbolon.rebut.demo.rush.OrderRecord;
import io.github.felixsimbolon.rebut.demo.rush.RushDriver;
import io.github.felixsimbolon.rebut.demo.rush.RushRun;
import io.github.felixsimbolon.rebut.demo.stream.Polled.Reading;
import io.github.felixsimbolon.rebut.demo.stream.Snapshot.*;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds one snapshot about twice a second and sends it to every open page. Sources are read in the background by
 * {@link Polled}, only while a page is watching or a rush is running, so an idle demo does not poll anything.
 */
@Component
public class SnapshotHub {

    /** @param onlyWhenPresent shown only if the service's page has the metric, so a number that exists only in some setups is not a misleading zero */
    record Metric(String label, String name, boolean onlyWhenPresent, String... labels) {

        Metric(String label, String name, String... labels) {
            this(label, name, false, labels);
        }
    }

    // Counters since each service started, a few that tell what the service just did.
    private static final Map<String, List<Metric>> SERVICE_METRICS = new LinkedHashMap<>();

    static {
        SERVICE_METRICS.put("gateway", List.of(
                new Metric("requests limited", "gateway_ratelimit_decisions_total", "outcome=\"limited\""),
                new Metric("let in by the room", "gateway_waitingroom_admitted_total")));
        SERVICE_METRICS.put("order-service", List.of(
                new Metric("orders confirmed", "order_transitions_total", "to=\"CONFIRMED\""),
                new Metric("orders expired", "order_transitions_total", "to=\"EXPIRED\""),
                new Metric("turned away at the door", "order_stockgate_turned_away_total", true)));
        SERVICE_METRICS.put("inventory-service", List.of(
                new Metric("holds placed", "inventory_holds_total", "outcome=\"held\""),
                new Metric("holds rejected", "inventory_holds_total", "outcome=\"rejected\""),
                new Metric("holds expired", "inventory_holds_expired_total")));
        SERVICE_METRICS.put("payment-service", List.of(
                new Metric("payments succeeded", "payment_outcomes_total", "outcome=\"succeeded\""),
                new Metric("payments declined", "payment_outcomes_total", "outcome=\"declined\""),
                new Metric("refunded", "payment_outcomes_total", "outcome=\"refunded\"")));
        SERVICE_METRICS.put("notification-service", List.of(
                new Metric("notifications sent", "notification_sent_total")));
        SERVICE_METRICS.put("fake-bank", List.of());
        SERVICE_METRICS.put("redis", List.of());
    }

    private final DemoProperties props;
    private final RushDriver driver;
    private final Backend backend;
    private final Containers containers;
    private final EventLog log;
    private final JsonMapper json;

    private final List<SseEmitter> viewers = new CopyOnWriteArrayList<>();
    private volatile String latestJson = "{}";
    private volatile boolean running = true;
    private volatile long lastAskedNanos = System.nanoTime() - TimeUnit.MINUTES.toNanos(1);

    private final Polled<List<CategoryView>> summary;
    private final Polled<Backend.RoomView> room;
    private final Polled<List<Snapshot.StandSeats>> seats;
    private final Polled<Promises.Charges> charges;
    private final Polled<Prometheus> gatewayMetrics;
    private final Polled<Map<String, Prometheus>> serviceMetrics;
    private final Polled<List<Containers.ServiceState>> docker;

    private Watch watch = new Watch(null);

    /** Per rush: the promise state with its memory, and which sell-out and promise changes were already logged. */
    private static final class Watch {

        final String runId;
        final Promises promises = new Promises();
        final Set<String> soldOutLogged = new HashSet<>();
        final Map<Integer, Promises.Status> promiseSeen = new HashMap<>();

        Watch(String runId) {
            this.runId = runId;
        }
    }

    public SnapshotHub(DemoProperties props, RushDriver driver, Backend backend, Containers containers, EventLog log,
            JsonMapper json) {
        this.props = props;
        this.driver = driver;
        this.backend = backend;
        this.containers = containers;
        this.log = log;
        this.json = json;
        summary = new Polled<>(Duration.ofMillis(400), () -> {
            RushRun run = driver.current();
            return run == null ? null : backend.summary(run.eventId);
        }, this::wanted);
        seats = new Polled<>(Duration.ofMillis(700), () -> {
            RushRun run = driver.current();
            if (run == null || !run.request.numberedSeats()) {
                return null;
            }
            List<Snapshot.StandSeats> stands = new ArrayList<>();
            for (RushRun.CategoryRef category : run.categories) {
                stands.add(new Snapshot.StandSeats(category.id().toString(),
                        backend.seatStates(run.eventId, category.id())));
            }
            return stands;
        }, this::wanted);
        room = new Polled<>(Duration.ofMillis(500), () -> {
            RushRun run = driver.current();
            return run == null || !run.request.waitingRoom() ? null : backend.roomStatus(run.eventId);
        }, this::wanted);
        charges = new Polled<>(Duration.ofMillis(1500), () -> {
            long started = System.nanoTime();
            return new Promises.Charges(backend.charges(), started);
        }, this::wanted);
        gatewayMetrics = new Polled<>(Duration.ofSeconds(2), () -> backend.metrics(props.managementUrl()), this::wanted);
        serviceMetrics = new Polled<>(Duration.ofSeconds(2), this::readServiceMetrics, this::wanted);
        docker = new Polled<>(Duration.ofSeconds(1), containers::states, this::wanted);
    }

    @PostConstruct
    void start() {
        summary.start("summary");
        room.start("room");
        seats.start("seats");
        charges.start("charges");
        gatewayMetrics.start("gateway-metrics");
        serviceMetrics.start("service-metrics");
        docker.start("docker");
        Thread.ofVirtual().name("snapshot-hub").start(this::loop);
    }

    @PreDestroy
    void stop() {
        running = false;
    }

    /** A new page: the latest snapshot at once, then one every interval. */
    public SseEmitter subscribe() {
        SseEmitter emitter = new SseEmitter(0L);
        viewers.add(emitter);
        emitter.onCompletion(() -> viewers.remove(emitter));
        emitter.onTimeout(() -> viewers.remove(emitter));
        emitter.onError(e -> viewers.remove(emitter));
        try {
            emitter.send(SseEmitter.event().data(build(), org.springframework.http.MediaType.APPLICATION_JSON));
        } catch (IOException | RuntimeException e) {
            viewers.remove(emitter);
        }
        return emitter;
    }

    /** The snapshot as JSON, for a page that cannot use the stream and for a quick look with curl. */
    public String current() {
        lastAskedNanos = System.nanoTime();
        return build();
    }

    private boolean wanted() {
        RushRun run = driver.current();
        boolean asked = System.nanoTime() - lastAskedNanos < TimeUnit.SECONDS.toNanos(5);
        return !viewers.isEmpty() || asked || (run != null && run.active());
    }

    private void loop() {
        while (running) {
            try {
                if (wanted()) {
                    String snapshot = build();
                    for (SseEmitter viewer : viewers) {
                        try {
                            viewer.send(SseEmitter.event().data(snapshot, org.springframework.http.MediaType.APPLICATION_JSON));
                        } catch (IOException | RuntimeException e) {
                            viewers.remove(viewer);
                        }
                    }
                }
                TimeUnit.MILLISECONDS.sleep(props.streamInterval().toMillis());
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                log.add("error", "A snapshot could not be built: " + e.getMessage());
            }
        }
    }

    private synchronized String build() {
        RushRun run = driver.current();
        Instant now = Instant.now();
        if (run != null && !run.id.equals(watch.runId)) {
            watch = new Watch(run.id);
        }

        Reading<List<CategoryView>> stands = summary.latest();
        // A read made before this rush existed has no value yet, which is not a failure.
        Source<List<CategoryView>> inventory = run == null || stands.ok() && stands.value() == null ? Source.none()
                : stands.ok() ? Source.ok(stands.value()) : Source.unavailable(stands.error());
        if (run != null && stands.ok() && stands.value() != null) {
            logSoldOut(run, stands.value());
        }

        List<Promise> promises = run == null ? List.of() : checkPromises(run, stands, now);
        logPromiseChanges(promises);

        Snapshot snapshot = new Snapshot(now.toEpochMilli(), rushView(run), inventory, buyersView(run), ordersView(run),
                roomView(run), gatewayView(run), servicesView(), log.recent(40), promises, latencyView(run), seatsView(run));
        latestJson = json.writeValueAsString(snapshot);
        return latestJson;
    }

    private List<Promise> checkPromises(RushRun run, Reading<List<CategoryView>> stands, Instant now) {
        List<Promises.OrderView> orders = run.orders.values().stream()
                .map(o -> new Promises.OrderView(o.id.toString(), o.status(), o.quantity, o.finalAtNanos())).toList();
        Reading<Promises.Charges> bank = charges.latest();
        Duration holdLimit = props.holdDuration().plus(props.holdMargin());
        return watch.promises.check(new Promises.Input(stands.ok() ? stands.value() : null, run.request.tickets(),
                run.confirmedTickets(), now, run.holdClockStart(), holdLimit, props.holdDuration(), props.holdMargin(), orders,
                bank.ok() ? bank.value() : null));
    }

    private void logSoldOut(RushRun run, List<CategoryView> stands) {
        for (CategoryView stand : stands) {
            if (stand.available() == 0 && watch.soldOutLogged.add(stand.name())) {
                log.add("sold-out", stand.name() + " has no tickets left.");
            }
        }
        if (stands.stream().allMatch(s -> s.available() == 0) && watch.soldOutLogged.add("*")) {
            log.add("sold-out", "Sold out: every stand has no tickets left to hold.");
        }
    }

    private void logPromiseChanges(List<Promise> promises) {
        for (Promise promise : promises) {
            Promises.Status before = watch.promiseSeen.put(promise.number(), promise.status());
            if (before != null && before != promise.status() && promise.status() != Promises.Status.pending) {
                log.add("promise", "Promise " + promise.number() + " (" + promise.title() + "): " + promise.status().name().toUpperCase() + ".");
            }
        }
    }

    private Snapshot.RushView rushView(RushRun run) {
        if (run == null) {
            return new Snapshot.RushView("idle", null, null, 0, 0, 0, false, 0, 0, null);
        }
        var request = run.request;
        return new Snapshot.RushView(run.state().name().toLowerCase(), run.id, run.eventId.toString(), request.buyers(),
                request.tickets(), request.bots(), request.waitingRoom(), request.waitingRoom() ? request.admitRate() : 0,
                run.startedAt.toEpochMilli(), run.endedAt() == null ? null : run.endedAt().toEpochMilli());
    }

    private Snapshot.BuyersView buyersView(RushRun run) {
        return run == null ? new Snapshot.BuyersView(Map.of(), 0) : new Snapshot.BuyersView(run.phases.view(), run.request.buyers());
    }

    private Snapshot.OrdersView ordersView(RushRun run) {
        if (run == null) {
            return new Snapshot.OrdersView(Map.of(), 0, 0, 0, new Snapshot.VisitorOrdersView(Map.of(), 0, 0));
        }
        Map<String, Long> visitorByStatus = run.visitorOrdersByStatus();
        int visitorOrders = (int) visitorByStatus.values().stream().mapToLong(Long::longValue).sum();
        return new Snapshot.OrdersView(run.ordersByStatus(), run.soldOutInQueue.get(), run.simulatedConfirmedTickets(),
                run.orders.size() - visitorOrders,
                new Snapshot.VisitorOrdersView(visitorByStatus, run.visitorConfirmedTickets(), visitorOrders));
    }

    static Snapshot.LatencyView latencyView(RushRun run) {
        return run == null ? new Snapshot.LatencyView(new Latency().view(), new Latency().view())
                : new Snapshot.LatencyView(run.buyerLatency.view(), run.botLatency.view());
    }

    private Source<List<Snapshot.StandSeats>> seatsView(RushRun run) {
        if (run == null || !run.request.numberedSeats()) {
            return Source.none();
        }
        Reading<List<Snapshot.StandSeats>> reading = seats.latest();
        if (!reading.ok()) {
            return Source.unavailable(reading.error());
        }
        return reading.value() == null ? Source.none() : Source.ok(reading.value());
    }

    private Source<Backend.RoomView> roomView(RushRun run) {
        if (run == null || !run.request.waitingRoom()) {
            return Source.none();
        }
        Reading<Backend.RoomView> reading = room.latest();
        if (!reading.ok()) {
            return Source.unavailable(reading.error());
        }
        return reading.value() == null ? Source.none() : Source.ok(reading.value());
    }

    private Snapshot.GatewayView gatewayView(RushRun run) {
        if (run == null) {
            return new Snapshot.GatewayView(null, null, null, Source.none());
        }
        Reading<Prometheus> reading = gatewayMetrics.latest();
        Source<Snapshot.GatewayMetrics> metrics;
        if (!reading.ok()) {
            metrics = Source.unavailable(reading.error());
        } else {
            Prometheus now = reading.value();
            Prometheus start = run.gatewayAtStart();
            metrics = Source.ok(new Snapshot.GatewayMetrics(
                    delta(now, start, "gateway_ratelimit_decisions_total", "outcome=\"limited\""),
                    delta(now, start, "gateway_waitingroom_tokens_rejected_total"),
                    delta(now, start, "gateway_waitingroom_joined_total"),
                    delta(now, start, "gateway_waitingroom_admitted_total"),
                    start != null));
        }
        return new Snapshot.GatewayView(run.buyerOrders.view(), run.botOrders.view(), run.visitorOrders.view(), metrics);
    }

    private static long delta(Prometheus now, Prometheus start, String name, String... labels) {
        double base = start == null ? 0 : start.sum(name, labels);
        return Math.max(0, Math.round(now.sum(name, labels) - base));
    }

    private Source<List<Snapshot.ServiceView>> servicesView() {
        Reading<List<Containers.ServiceState>> states = docker.latest();
        Reading<Map<String, Prometheus>> metrics = serviceMetrics.latest();
        List<Snapshot.ServiceView> views = new ArrayList<>();
        for (Map.Entry<String, List<Metric>> entry : SERVICE_METRICS.entrySet()) {
            String name = entry.getKey();
            boolean controllable = Containers.ALLOWED.contains(name);
            String state = null;
            if (controllable && states.ok()) {
                state = states.value().stream().filter(s -> s.name().equals(name)).map(Containers.ServiceState::state).findFirst().orElse("missing");
            }
            Boolean responding = null;
            Map<String, Long> numbers = new LinkedHashMap<>();
            if (!entry.getValue().isEmpty() || metrics.ok() && metrics.value().containsKey(name)) {
                Prometheus page = metrics.ok() ? metrics.value().get(name) : null;
                responding = page != null;
                if (page != null) {
                    numbers.putAll(numbersOf(entry.getValue(), page));
                }
            }
            views.add(new Snapshot.ServiceView(name, state, controllable, responding, numbers));
        }
        if (!states.ok() && !metrics.ok()) {
            return Source.unavailable(states.error());
        }
        return Source.ok(views);
    }

    static Map<String, Long> numbersOf(List<Metric> metrics, Prometheus page) {
        Map<String, Long> numbers = new LinkedHashMap<>();
        for (Metric metric : metrics) {
            if (!metric.onlyWhenPresent() || page.has(metric.name())) {
                numbers.put(metric.label(), Math.round(page.sum(metric.name(), metric.labels())));
            }
        }
        return numbers;
    }

    private Map<String, Prometheus> readServiceMetrics() throws InterruptedException {
        Map<String, Prometheus> pages = new HashMap<>();
        for (Map.Entry<String, String> target : props.metrics().entrySet()) {
            try {
                pages.put(target.getKey(), backend.metrics(target.getValue()));
            } catch (IOException e) {
                pages.put(target.getKey(), null);
            }
        }
        return pages;
    }
}
