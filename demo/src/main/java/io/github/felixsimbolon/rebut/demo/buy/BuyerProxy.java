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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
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
 * The calls of the Buy it yourself panel and the store, forwarded to the gateway with one buyer's token: a browser tab on
 * the load test page, an account in the store. The panel never talks to the gateway itself. The visitor's orders join the rush's orders, so the three promises check them too, and
 * a follower keeps their status current when the page is closed.
 */
@Component
public class BuyerProxy {

    /** What the gateway answered. {@code retryAfter} is its Retry-After in seconds, null when absent. */
    public record Proxied(int status, String body, Long retryAfter) {
    }

    /**
     * {@code email} is optional: where the confirmation mail goes. It is sent to Order and kept nowhere in the demo.
     * The last three are for reserved seating and go to Order as they are: seatIds names seats (quantity may then be
     * left out), bestAvailable and together say how Inventory should pick them.
     */
    public record Place(UUID categoryId, Integer quantity, String admissionToken, String idempotencyKey, String email,
            List<UUID> seatIds, Boolean bestAvailable, Boolean together) {

        public Place(UUID categoryId, Integer quantity, String admissionToken, String idempotencyKey, String email) {
            this(categoryId, quantity, admissionToken, idempotencyKey, email, null, null, null);
        }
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
    public Proxied join(Buyer buyer) throws IOException, InterruptedException {
        return join(buyer, currentRun().eventId);
    }

    public Proxied join(Buyer buyer, UUID eventId) throws IOException, InterruptedException {
        return forward(http.post(queueUrl(eventId), null, who(buyer)));
    }

    public Proxied queuePlace(Buyer buyer) throws IOException, InterruptedException {
        return queuePlace(buyer, currentRun().eventId);
    }

    public Proxied queuePlace(Buyer buyer, UUID eventId) throws IOException, InterruptedException {
        return forward(http.get(queueUrl(eventId) + "/me", who(buyer)));
    }

    /** The public record of the event's lottery, as someone without an account reads it. */
    public Proxied draw(String address, UUID eventId) throws IOException, InterruptedException {
        return forward(http.get(queueUrl(eventId) + "/draw", from(address)));
    }

    /** The same record for a logged in buyer: the token lets the gateway mark their entry. */
    public Proxied draw(Buyer buyer, UUID eventId) throws IOException, InterruptedException {
        return forward(http.get(queueUrl(eventId) + "/draw", who(buyer)));
    }

    /** Every event, newest first, as the gateway lists them. */
    public Proxied events(String address) throws IOException, InterruptedException {
        return forward(http.get(props.gatewayUrl() + "/events", from(address)));
    }

    /** One event with its venue, city, start time and description, or the gateway's 404. */
    public Proxied event(String address, UUID eventId) throws IOException, InterruptedException {
        return forward(http.get(props.gatewayUrl() + "/events/" + eventId, from(address)));
    }

    public Proxied categories(String address, UUID eventId) throws IOException, InterruptedException {
        return forward(http.get(props.gatewayUrl() + "/events/" + eventId + "/categories", from(address)));
    }

    /** Every seat of a reserved category and whether it is free; the gateway's 404 for any other category. */
    public Proxied seats(String address, UUID eventId, UUID categoryId) throws IOException, InterruptedException {
        return forward(http.get(props.gatewayUrl() + "/events/" + eventId + "/categories/" + categoryId + "/seats",
                from(address)));
    }

    /** This visitor's orders, newest first. The gateway scopes them by the buyer id, so no one sees another's. */
    public Proxied orders(Buyer buyer) throws IOException, InterruptedException {
        return forward(http.get(props.gatewayUrl() + "/orders", who(buyer)));
    }

    /** The gateway answers 409 with a message when the order is no longer HELD, and 404 when it is not this buyer's. */
    public Proxied cancel(Buyer buyer, UUID orderId) throws IOException, InterruptedException {
        return forward(http.post(props.gatewayUrl() + "/orders/" + orderId + "/cancel", null, who(buyer)));
    }

    /** The rush panel's order: the category must belong to the current rush's event. */
    public Proxied place(Buyer buyer, Place place) throws IOException, InterruptedException {
        RushRun run = currentRun();
        return submit(buyer, place, run, true);
    }

    /**
     * The store's order, for any event. The visitor's orders on the rush's event also join the rush's tracking, so the
     * three promises check them; on any other event the gateway's answer is all there is to track.
     */
    public Proxied place(Buyer buyer, UUID eventId, Place place) throws IOException, InterruptedException {
        RushRun run = driver.current();
        boolean inRush = run != null && run.eventId.equals(eventId);
        return submit(buyer, place, inRush ? run : null, false);
    }

    private Proxied submit(Buyer buyer, Place place, RushRun run, boolean categoryInRun)
            throws IOException, InterruptedException {
        List<UUID> seatIds = place.seatIds() == null ? List.of() : place.seatIds();
        int quantity = place.quantity() != null ? place.quantity() : seatIds.size();
        if (quantity < 1 || quantity > props.maxTicketsPerOrder()) {
            throw new IllegalArgumentException("Quantity must be between 1 and " + props.maxTicketsPerOrder());
        }
        if (!seatIds.isEmpty() && (seatIds.size() != quantity || new HashSet<>(seatIds).size() != quantity)) {
            throw new IllegalArgumentException("Name each seat once, and as many seats as the quantity.");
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
        Map<String, String> headers = new HashMap<>(who(buyer));
        headers.put("Idempotency-Key", key);
        if (place.admissionToken() != null && !place.admissionToken().isBlank()) {
            headers.put("X-Admission-Token", place.admissionToken());
        }
        Map<String, Object> order = new LinkedHashMap<>();
        order.put("categoryId", place.categoryId());
        order.put("quantity", quantity);
        if (!seatIds.isEmpty()) {
            order.put("seatIds", seatIds);
        }
        if (place.bestAvailable() != null) {
            order.put("bestAvailable", place.bestAvailable());
        }
        if (place.together() != null) {
            order.put("together", place.together());
        }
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
            OrderRecord fresh = new OrderRecord(orderId, buyer.id(), quantity, true);
            // A retry with the same key returns the same order, which already has its follower.
            if (run.addVisitorOrder(fresh) == fresh) {
                follow(fresh, buyer);
            }
        }
        return forward(reply);
    }

    /** The order as the gateway shows it now, with this demo's clock so the page can count down to the hold deadline. */
    public Proxied order(Buyer buyer, UUID orderId) throws IOException, InterruptedException {
        Reply reply = http.get(props.gatewayUrl() + "/orders/" + orderId, who(buyer));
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

    public Proxied pay(Buyer buyer, UUID orderId, String card) throws IOException, InterruptedException {
        String token = card == null ? null : CARDS.get(card);
        if (token == null) {
            throw new IllegalArgumentException("The card must be one of " + new TreeSet<>(CARDS.keySet()));
        }
        Map<String, String> headers = who(buyer);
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

    private static Map<String, String> who(Buyer buyer) throws IOException, InterruptedException {
        return Map.of("Authorization", "Bearer " + buyer.token().value());
    }

    /** A public read carries no token, only the address the gateway counts it against. */
    private static Map<String, String> from(String address) {
        return Map.of("X-Forwarded-For", address);
    }

    /** The buyer id of a browser tab with no account. The "you-" prefix keeps it apart from the simulated buyers' and the bots' ids. */
    public static String visitorBuyer(String visitorId) {
        if (visitorId == null || !VISITOR_ID.matcher(visitorId).matches()) {
            throw new IllegalArgumentException("X-Visitor-Id must be 8 to 64 letters, digits or dashes");
        }
        return "you-" + visitorId;
    }

    private static Proxied forward(Reply reply) {
        return new Proxied(reply.status(), reply.body(), reply.retryAfter());
    }

    /** The only writer of a visitor order's status, so the promises see it settle even when the page was closed. */
    private void follow(OrderRecord order, Buyer buyer) {
        Duration longest = props.followLimit();
        Thread.ofVirtual().name("visitor-" + order.id.toString().substring(0, 8)).start(() -> {
            long giveUp = System.nanoTime() + longest.toNanos();
            try {
                while (System.nanoTime() < giveUp) {
                    refresh(order, buyer);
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

    private void refresh(OrderRecord order, Buyer buyer) throws InterruptedException {
        try {
            Reply reply = http.get(props.gatewayUrl() + "/orders/" + order.id, who(buyer));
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
