package io.github.felixsimbolon.rebut.demo.buy;

import io.github.felixsimbolon.rebut.demo.Backend;
import io.github.felixsimbolon.rebut.demo.DemoProperties;
import io.github.felixsimbolon.rebut.demo.Upstream;
import io.github.felixsimbolon.rebut.demo.Upstream.Reply;
import io.github.felixsimbolon.rebut.demo.rush.EventLog;
import io.github.felixsimbolon.rebut.demo.rush.OrderRecord;
import io.github.felixsimbolon.rebut.demo.rush.RushDriver;
import io.github.felixsimbolon.rebut.demo.rush.RushRun;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The calls of the Buy it yourself panel, forwarded to the gateway as one buyer per browser tab. The panel never
 * talks to the gateway itself. The visitor's orders join the rush's orders, so the three promises check them too, and
 * a follower keeps their status current when the page is closed.
 */
@Component
public class BuyerProxy {

    /** What the gateway answered. {@code retryAfter} is its Retry-After in seconds, null when absent. */
    public record Proxied(int status, String body, Long retryAfter) {
    }

    /** {@code email} is optional: where the confirmation mail goes. It is sent to Order and kept nowhere in the demo. */
    public record Place(UUID categoryId, Integer quantity, String admissionToken, String idempotencyKey, String email) {
    }

    /** The panel's card names and the fake bank token each one stands for. */
    static final Map<String, String> CARDS = Map.of("ok", "tok_ok", "decline", "tok_decline", "slow", "tok_slow",
            "no_reply", "tok_no_reply");

    private static final Pattern VISITOR_ID = Pattern.compile("[A-Za-z0-9-]{8,64}");
    private static final int MAX_KEY_LENGTH = 128;
    /** The same loose shape and length limit as Order's, so a bad address is refused before the visitor waits in the queue. */
    private static final Pattern EMAIL_SHAPE = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");
    private static final int MAX_EMAIL_LENGTH = 254;
    private static final Duration FOLLOW_EVERY = Duration.ofSeconds(1);

    private final DemoProperties props;
    private final Upstream http;
    private final Backend backend;
    private final RushDriver driver;
    private final JsonMapper json;
    private final EventLog log;
    private final Duration followEvery;
    /** Orders a pay call was already sent for, so a second click cannot pay twice even before the gateway answers. */
    private final Set<UUID> payStarted = ConcurrentHashMap.newKeySet();

    @Autowired
    public BuyerProxy(DemoProperties props, Upstream http, Backend backend, RushDriver driver, JsonMapper json,
            EventLog log) {
        this(props, http, backend, driver, json, log, FOLLOW_EVERY);
    }

    BuyerProxy(DemoProperties props, Upstream http, Backend backend, RushDriver driver, JsonMapper json, EventLog log,
            Duration followEvery) {
        this.props = props;
        this.http = http;
        this.backend = backend;
        this.driver = driver;
        this.json = json;
        this.log = log;
        this.followEvery = followEvery;
    }

    /** Joining again keeps the place. A CLOSED answer means this event has no room and the order needs no token. */
    public Proxied join(String visitorId) throws IOException, InterruptedException {
        return join(visitorId, currentRun().eventId);
    }

    public Proxied join(String visitorId, UUID eventId) throws IOException, InterruptedException {
        return forward(http.post(queueUrl(eventId), null, who(visitorId)));
    }

    public Proxied queuePlace(String visitorId) throws IOException, InterruptedException {
        return queuePlace(visitorId, currentRun().eventId);
    }

    public Proxied queuePlace(String visitorId, UUID eventId) throws IOException, InterruptedException {
        return forward(http.get(queueUrl(eventId) + "/me", who(visitorId)));
    }

    /** Every event, newest first, as the gateway lists them. */
    public Proxied events(String visitorId) throws IOException, InterruptedException {
        return forward(http.get(props.gatewayUrl() + "/events", who(visitorId)));
    }

    /** One event with its venue, city, start time and description, or the gateway's 404. */
    public Proxied event(String visitorId, UUID eventId) throws IOException, InterruptedException {
        return forward(http.get(props.gatewayUrl() + "/events/" + eventId, who(visitorId)));
    }

    public Proxied categories(String visitorId, UUID eventId) throws IOException, InterruptedException {
        return forward(http.get(props.gatewayUrl() + "/events/" + eventId + "/categories", who(visitorId)));
    }

    /** This visitor's orders, newest first. The gateway scopes them by the buyer id, so no one sees another's. */
    public Proxied orders(String visitorId) throws IOException, InterruptedException {
        return forward(http.get(props.gatewayUrl() + "/orders", who(visitorId)));
    }

    /** The gateway answers 409 with a message when the order is no longer HELD, and 404 when it is not this buyer's. */
    public Proxied cancel(String visitorId, UUID orderId) throws IOException, InterruptedException {
        return forward(http.post(props.gatewayUrl() + "/orders/" + orderId + "/cancel", null, who(visitorId)));
    }

    /** The rush panel's order: the category must belong to the current rush's event. */
    public Proxied place(String visitorId, Place place) throws IOException, InterruptedException {
        RushRun run = currentRun();
        return submit(visitorId, place, run, true);
    }

    /**
     * The store's order, for any event. The visitor's orders on the rush's event also join the rush's tracking, so the
     * three promises check them; on any other event the gateway's answer is all there is to track.
     */
    public Proxied place(String visitorId, UUID eventId, Place place) throws IOException, InterruptedException {
        RushRun run = driver.current();
        boolean inRush = run != null && run.eventId.equals(eventId);
        return submit(visitorId, place, inRush ? run : null, false);
    }

    private Proxied submit(String visitorId, Place place, RushRun run, boolean categoryInRun)
            throws IOException, InterruptedException {
        String buyerId = buyerId(visitorId);
        int quantity = place.quantity() == null ? 0 : place.quantity();
        if (quantity < 1 || quantity > props.maxTicketsPerOrder()) {
            throw new IllegalArgumentException("Quantity must be between 1 and " + props.maxTicketsPerOrder());
        }
        String key = place.idempotencyKey();
        if (key == null || key.isBlank() || key.length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException("The idempotency key is required and at most " + MAX_KEY_LENGTH + " characters");
        }
        String email = email(place.email());
        if (place.categoryId() == null) {
            throw new IllegalStateException("Pick a category first.");
        }
        if (categoryInRun && run.categories.stream().noneMatch(c -> c.id().equals(place.categoryId()))) {
            throw new IllegalStateException("That stand is not in the current event. Pick one again.");
        }
        Map<String, String> headers = new HashMap<>(who(visitorId));
        headers.put("Idempotency-Key", key);
        if (place.admissionToken() != null && !place.admissionToken().isBlank()) {
            headers.put("X-Admission-Token", place.admissionToken());
        }
        Map<String, Object> order = new LinkedHashMap<>();
        order.put("categoryId", place.categoryId());
        order.put("quantity", quantity);
        if (email != null) {
            order.put("email", email);
        }
        String body = json.writeValueAsString(order);
        Reply reply = http.post(props.gatewayUrl() + "/orders", body, headers);
        if (run != null) {
            run.visitorOrders.record(reply.status());
        }
        if (reply.status() == 202 && run != null) {
            UUID orderId = UUID.fromString(json.readTree(reply.body()).path("orderId").asString());
            OrderRecord fresh = new OrderRecord(orderId, buyerId, quantity, true);
            // A retry with the same key returns the same order, which already has its follower.
            if (run.addVisitorOrder(fresh) == fresh) {
                follow(fresh);
            }
        }
        return forward(reply);
    }

    /** The order as the gateway shows it now, with this demo's clock so the page can count down to the hold deadline. */
    public Proxied order(String visitorId, UUID orderId) throws IOException, InterruptedException {
        Reply reply = http.get(props.gatewayUrl() + "/orders/" + orderId, who(visitorId));
        if (reply.status() != 200) {
            return forward(reply);
        }
        JsonNode view = json.readTree(reply.body());
        if (view instanceof ObjectNode node) {
            node.put("serverTime", System.currentTimeMillis());
            return new Proxied(200, json.writeValueAsString(node), null);
        }
        return forward(reply);
    }

    public Proxied pay(String visitorId, UUID orderId, String card) throws IOException, InterruptedException {
        String token = card == null ? null : CARDS.get(card);
        if (token == null) {
            throw new IllegalArgumentException("The card must be one of " + new TreeSet<>(CARDS.keySet()));
        }
        Map<String, String> headers = who(visitorId);
        if (!payStarted.add(orderId)) {
            throw new IllegalStateException("This order is already paid or being paid.");
        }
        boolean sent = false;
        try {
            Reply reply = http.post(props.gatewayUrl() + "/orders/" + orderId + "/pay",
                    json.writeValueAsString(Map.of("paymentMethod", token)), headers);
            sent = reply.status() == 202;
            return forward(reply);
        } finally {
            if (!sent) {
                payStarted.remove(orderId);
            }
        }
    }

    /** Empty means none. The message never repeats the address, because a refusal can end up in a log. */
    private static String email(String given) {
        if (given == null || given.isBlank()) {
            return null;
        }
        String address = given.strip();
        if (address.length() > MAX_EMAIL_LENGTH || !EMAIL_SHAPE.matcher(address).matches()) {
            throw new IllegalArgumentException("That does not look like an email address. Use name@example.com or leave it empty.");
        }
        return address;
    }

    private RushRun currentRun() {
        RushRun run = driver.current();
        if (run == null) {
            throw new IllegalStateException("There is no event yet. Start a rush first.");
        }
        return run;
    }

    private String queueUrl(UUID eventId) {
        return props.gatewayUrl() + "/events/" + eventId + "/queue";
    }

    private Map<String, String> who(String visitorId) {
        return Map.of("X-Buyer-Id", buyerId(visitorId));
    }

    /** The "you-" prefix keeps a visitor's id apart from the simulated buyers' and the bots' ids. */
    static String buyerId(String visitorId) {
        if (visitorId == null || !VISITOR_ID.matcher(visitorId).matches()) {
            throw new IllegalArgumentException("X-Visitor-Id must be 8 to 64 letters, digits or dashes");
        }
        return "you-" + visitorId;
    }

    private static Proxied forward(Reply reply) {
        return new Proxied(reply.status(), reply.body(), reply.retryAfter());
    }

    /** The only writer of a visitor order's status, so the promises see it settle even when the page was closed. */
    private void follow(OrderRecord order) {
        Duration longest = props.followLimit();
        Thread.ofVirtual().name("visitor-" + order.id.toString().substring(0, 8)).start(() -> {
            long giveUp = System.nanoTime() + longest.toNanos();
            try {
                while (System.nanoTime() < giveUp) {
                    refresh(order);
                    if (settled(order)) {
                        return;
                    }
                    Thread.sleep(followEvery);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                log.add("error", "Following a visitor order failed: " + e.getMessage());
            }
        });
    }

    private void refresh(OrderRecord order) throws InterruptedException {
        try {
            Reply reply = http.get(props.gatewayUrl() + "/orders/" + order.id, Map.of("X-Buyer-Id", order.buyerId));
            if (reply.status() == 200) {
                order.update(json.readTree(reply.body()).path("status").asString());
            }
        } catch (IOException e) {
            // The next look tries again; a status that is out of date only keeps the promises pending.
        }
    }

    /** An EXPIRED order that the bank charged is not settled: its refund is on the way. */
    private boolean settled(OrderRecord order) throws InterruptedException {
        String status = order.status();
        if (OrderRecord.SETTLED.contains(status)) {
            return true;
        }
        if (!status.equals("EXPIRED")) {
            return false;
        }
        try {
            String charge = backend.charges().get(order.id.toString());
            return charge == null || "DECLINED".equals(charge);
        } catch (IOException e) {
            return false;
        }
    }
}
