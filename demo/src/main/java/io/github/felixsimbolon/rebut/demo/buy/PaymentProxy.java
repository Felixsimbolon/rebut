package io.github.felixsimbolon.rebut.demo.buy;

import io.github.felixsimbolon.rebut.demo.DemoProperties;
import io.github.felixsimbolon.rebut.demo.Upstream;
import io.github.felixsimbolon.rebut.demo.Upstream.Reply;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Proxied;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Rebut Pay, the simulated bank page: looks a payment code up and pays it, with no account. The gateway wants a
 * buyer id to count requests against, so the payer is named by the page's visitor id or its address.
 */
@Component
public class PaymentProxy {

    static final Pattern CODE = Pattern.compile("\\d{16}");
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
    /** The gateway counts the directory lookups against this id, apart from every visitor and account. */
    private static final String DIRECTORY_BUYER = "demo-directory";
    private static final int DIRECTORY_EVENTS = 50;
    private static final Duration LABEL_TTL = Duration.ofMinutes(2);
    private static final Duration LOOKUP_GAP = Duration.ofSeconds(5);
    static final String NOT_FOUND = "{\"message\":\"No payment with this code\"}";

    /** Where a category sits, so the payment page can say which event the code is for. */
    private record Label(UUID eventId, String eventName, String categoryName, String venue, String city, String startsAt,
            long at) {
    }

    private final DemoProperties props;
    private final Upstream http;
    private final JsonMapper json;
    private final Map<UUID, Label> labels = new ConcurrentHashMap<>();
    private volatile long lastLookup;

    public PaymentProxy(DemoProperties props, Upstream http, JsonMapper json) {
        this.props = props;
        this.http = http;
        this.json = json;
    }

    /** Spaces and dashes are what a person pastes between the groups of four; they are not part of the code. */
    public static String clean(String code) {
        return code == null ? "" : code.replaceAll("[\\s-]", "");
    }

    /** The payment as Order shows it, plus the event and category names and this service's clock for the countdown. */
    public Proxied payment(String payerId, String rawCode) throws IOException, InterruptedException {
        String code = clean(rawCode);
        if (!CODE.matcher(code).matches()) {
            return new Proxied(404, NOT_FOUND, null);
        }
        Reply reply = http.get(props.gatewayUrl() + "/payments/" + code, Map.of("X-Buyer-Id", payerId));
        if (reply.status() != 200) {
            return forward(reply);
        }
        JsonNode view = json.readTree(reply.body());
        if (!(view instanceof ObjectNode node)) {
            return forward(reply);
        }
        node.put("serverTime", System.currentTimeMillis());
        UUID categoryId = uuid(node.path("categoryId").asString());
        Label label = categoryId == null ? null : label(categoryId);
        if (label != null) {
            node.put("eventId", label.eventId().toString());
            node.put("eventName", label.eventName());
            node.put("categoryName", label.categoryName());
            if (label.venue() != null) node.put("venue", label.venue());
            if (label.city() != null) node.put("city", label.city());
            if (label.startsAt() != null) node.put("startsAt", label.startsAt());
        }
        return new Proxied(200, json.writeValueAsString(node), null);
    }

    /**
     * Pays the code with a test card. The same key on a retry of one click makes Order answer the same, so the page
     * keeps its key until the click is settled. A missing key is made here, one per call.
     */
    public Proxied pay(String payerId, String rawCode, String card, String key) throws IOException, InterruptedException {
        String code = clean(rawCode);
        String token = card == null ? null : BuyerProxy.CARDS.get(card);
        if (token == null) {
            throw new IllegalArgumentException("The card must be one of " + new TreeSet<>(BuyerProxy.CARDS.keySet()));
        }
        if (key != null && !key.isBlank() && !KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("The idempotency key is at most 128 letters, digits or . _ : -");
        }
        if (!CODE.matcher(code).matches()) {
            return new Proxied(404, NOT_FOUND, null);
        }
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Buyer-Id", payerId);
        headers.put("Idempotency-Key", key == null || key.isBlank() ? UUID.randomUUID().toString() : key);
        return forward(http.post(props.gatewayUrl() + "/payments/" + code + "/pay",
                json.writeValueAsString(Map.of("card", token)), headers));
    }

    private Label label(UUID categoryId) throws InterruptedException {
        Label known = labels.get(categoryId);
        long now = System.currentTimeMillis();
        if (known != null && now - known.at() < LABEL_TTL.toMillis()) {
            return known;
        }
        if (now - lastLookup >= LOOKUP_GAP.toMillis()) {
            lastLookup = now;
            try {
                fill(categoryId);
            } catch (IOException e) {
                // The page still has the amount and the deadline; only the names are missing.
            }
        }
        return labels.get(categoryId);
    }

    private void fill(UUID wanted) throws IOException, InterruptedException {
        Map<String, String> as = Map.of("X-Buyer-Id", DIRECTORY_BUYER);
        Reply list = http.get(props.gatewayUrl() + "/events", as);
        if (list.status() != 200) {
            return;
        }
        int seen = 0;
        for (JsonNode event : json.readTree(list.body())) {
            if (seen++ >= DIRECTORY_EVENTS) {
                return;
            }
            UUID eventId = uuid(event.path("id").asString());
            if (eventId == null) {
                continue;
            }
            Reply categories = http.get(props.gatewayUrl() + "/events/" + eventId + "/categories", as);
            if (categories.status() != 200) {
                return;
            }
            boolean found = false;
            for (JsonNode category : json.readTree(categories.body())) {
                UUID id = uuid(category.path("id").asString());
                if (id == null) {
                    continue;
                }
                labels.put(id, new Label(eventId, event.path("name").asString(), category.path("name").asString(),
                        text(event, "venue"), text(event, "city"), text(event, "startsAt"), System.currentTimeMillis()));
                found |= id.equals(wanted);
            }
            if (found) {
                return;
            }
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() ? value.stringValue() : null;
    }

    private static UUID uuid(String text) {
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Proxied forward(Reply reply) {
        return new Proxied(reply.status(), reply.body(), reply.retryAfter());
    }
}
