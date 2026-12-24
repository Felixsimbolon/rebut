package io.github.felixsimbolon.rebut.demo.admin;

import io.github.felixsimbolon.rebut.demo.DemoProperties;
import io.github.felixsimbolon.rebut.demo.Upstream;
import io.github.felixsimbolon.rebut.demo.Upstream.Reply;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Proxied;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Manage events page's calls. Inventory's admin endpoints and the gateway's management port are only on the
 * compose network, so the page reaches them through here. Statuses and bodies go back as the other service sent them,
 * so a 409 from Inventory arrives with its own message.
 */
@Component
public class AdminProxy {

    /** The seats of a reserved category, as Inventory reads them. */
    public record Layout(Integer rows, Integer seatsPerRow, String section) {
    }

    private static final List<String> EVENT_DETAILS = List.of("venue", "city", "startsAt", "description");

    private final DemoProperties props;
    private final Upstream http;
    private final JsonMapper json;

    public AdminProxy(DemoProperties props, Upstream http, JsonMapper json) {
        this.props = props;
        this.http = http;
        this.json = json;
    }

    /** The events the gateway lists, newest first. Inventory's admin side has no list. */
    public Proxied events(String address) throws IOException, InterruptedException {
        return forward(http.get(props.gatewayUrl() + "/events", from(address)));
    }

    /** Name, price, total and available of each category, from the gateway's public list. */
    public Proxied categories(String address, UUID eventId) throws IOException, InterruptedException {
        return forward(http.get(props.gatewayUrl() + "/events/" + eventId + "/categories", from(address)));
    }

    /** Total, available, held and sold per category, summed from the hold table by Inventory. */
    public Proxied summary(UUID eventId) throws IOException, InterruptedException {
        return forward(http.get(props.inventoryUrl() + "/admin/events/" + eventId + "/summary", Map.of()));
    }

    /** The details are passed on as sent, null ones left out; Inventory checks their lengths and the start time. */
    public Proxied createEvent(String name, JsonNode details) throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", requiredName(name));
        for (String field : EVENT_DETAILS) {
            if (details != null && details.hasNonNull(field)) {
                body.put(field, details.get(field));
            }
        }
        return forward(http.post(props.inventoryUrl() + "/admin/events", json.writeValueAsString(body), Map.of()));
    }

    /**
     * Only the fields the page sent go on. A detail sent as null goes on as null because that clears it, which is why
     * this reads the raw body and not a record whose missing fields are also null.
     */
    public Proxied editEvent(UUID eventId, JsonNode fields) throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        if (fields != null && fields.has("name")) {
            body.put("name", requiredName(fields.get("name").isString() ? fields.get("name").stringValue() : null));
        }
        for (String field : EVENT_DETAILS) {
            if (fields != null && fields.has(field)) {
                body.put(field, fields.get(field));
            }
        }
        if (body.isEmpty()) {
            throw new IllegalArgumentException("Send at least one of name, venue, city, startsAt and description");
        }
        return forward(http.patch(props.inventoryUrl() + "/admin/events/" + eventId, json.writeValueAsString(body),
                Map.of()));
    }

    /** Inventory refuses with 409 while a category of the event has a hold. */
    public Proxied deleteEvent(UUID eventId) throws IOException, InterruptedException {
        return forward(http.delete(props.inventoryUrl() + "/admin/events/" + eventId));
    }

    /** A layout makes a reserved category, whose total is the number of its seats; otherwise the total is given. */
    public Proxied createCategory(UUID eventId, String name, Integer total, Long price, Layout layout)
            throws IOException, InterruptedException {
        if (layout == null && (total == null || total < 1)) {
            throw new IllegalArgumentException("The total must be a whole number of at least 1");
        }
        if (layout != null && (layout.rows() == null || layout.rows() < 1 || layout.seatsPerRow() == null
                || layout.seatsPerRow() < 1)) {
            throw new IllegalArgumentException("Rows and seats per row must be whole numbers of at least 1");
        }
        if (price == null || price < 1) {
            throw new IllegalArgumentException("The price must be a whole number of at least 1");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", requiredName(name));
        if (total != null) {
            body.put("total", total);
        }
        body.put("price", price);
        if (layout != null) {
            body.put("layout", layout);
        }
        return forward(http.post(props.inventoryUrl() + "/admin/events/" + eventId + "/categories",
                json.writeValueAsString(body), Map.of()));
    }

    /** Any of name, price and total; the ones left out stay as they are. Inventory answers 409 if the total would go below what is held or sold. */
    public Proxied updateCategory(UUID categoryId, String name, Long price, Integer total)
            throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        if (name != null) {
            body.put("name", requiredName(name));
        }
        if (price != null) {
            body.put("price", price);
        }
        if (total != null) {
            body.put("total", total);
        }
        if (body.isEmpty()) {
            throw new IllegalArgumentException("Send at least one of name, price and total");
        }
        return forward(http.patch(props.inventoryUrl() + "/admin/categories/" + categoryId, json.writeValueAsString(body),
                Map.of()));
    }

    /** Inventory refuses with 409 while the category has a hold. */
    public Proxied deleteCategory(UUID categoryId) throws IOException, InterruptedException {
        return forward(http.delete(props.inventoryUrl() + "/admin/categories/" + categoryId));
    }

    /** Answers {"open":false} when the event has no room, so the page does not have to read a 404 as news. */
    public Proxied room(UUID eventId) throws IOException, InterruptedException {
        Reply reply = http.get(roomUrl(eventId), Map.of());
        if (reply.status() == 404) {
            return closed();
        }
        return fromManagement(reply);
    }

    /**
     * What the page asks of an open room. For {@code opensAt} and {@code targetP95Ms} null means not sent, so the
     * gateway keeps the room's opening time and picks its own target.
     */
    public record RoomRequest(Integer rate, String opensAt, boolean adaptive, Integer minRate, Integer maxRate,
            Long targetP95Ms) {
    }

    /** Opens the room, or changes the settings of an open one. The gateway fixes the room's categories at this moment. */
    public Proxied openRoom(UUID eventId, RoomRequest room) throws IOException, InterruptedException {
        int most = props.limits().admitRate();
        Integer rate = room.rate();
        if (rate == null || rate < 1 || rate > most) {
            throw new IllegalArgumentException("The admit rate must be between 1 and " + most + " per second");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("rate", rate);
        if (room.opensAt() != null && !room.opensAt().isBlank()) {
            body.put("opensAt", room.opensAt());
        }
        if (room.adaptive()) {
            // Both ends are required here: the gateway's default ceiling could be above what this demo allows.
            Integer min = room.minRate();
            Integer max = room.maxRate();
            if (min == null || max == null || min < 1 || min > rate || max < rate || max > most) {
                throw new IllegalArgumentException("An adaptive room needs 1 <= lowest rate <= starting rate"
                        + " <= highest rate <= " + most);
            }
            body.put("mode", "ADAPTIVE");
            body.put("minRate", min);
            body.put("maxRate", max);
            if (room.targetP95Ms() != null) {
                if (room.targetP95Ms() < 1) {
                    throw new IllegalArgumentException("The target p95 must be at least 1 millisecond");
                }
                body.put("targetP95", room.targetP95Ms() + "ms");
            }
        }
        return fromManagement(http.post(roomUrl(eventId), json.writeValueAsString(body), Map.of()));
    }

    /** Closing a room that is already closed is fine. */
    public Proxied closeRoom(UUID eventId) throws IOException, InterruptedException {
        Reply reply = http.delete(roomUrl(eventId));
        if (reply.status() == 404) {
            return closed();
        }
        return fromManagement(reply);
    }

    private String roomUrl(UUID eventId) {
        return props.managementUrl() + "/actuator/waitingroom/" + eventId;
    }

    private Proxied closed() {
        return new Proxied(200, "{\"open\":false}", null);
    }

    /** The management port reports a failure as {"error"}; the page reads {"message"} everywhere. */
    private Proxied fromManagement(Reply reply) {
        if (reply.is2xx()) {
            return forward(reply);
        }
        String message = "The waiting room answered " + reply.status() + ".";
        try {
            JsonNode body = json.readTree(reply.body());
            if (body.hasNonNull("error")) {
                message = body.path("error").asString();
            }
        } catch (RuntimeException e) {
            // A body that is not JSON keeps the generic message.
        }
        return new Proxied(reply.status(), json.writeValueAsString(Map.of("message", message)), null);
    }

    /** The gateway counts public reads per client address, so the browser's goes along. */
    private static Map<String, String> from(String address) {
        return Map.of("X-Forwarded-For", address);
    }

    private static String requiredName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("The name cannot be empty");
        }
        return name.strip();
    }

    private static Proxied forward(Reply reply) {
        return new Proxied(reply.status(), reply.body(), reply.retryAfter());
    }
}
