package io.github.felixsimbolon.rebut.demo;

import io.github.felixsimbolon.rebut.demo.Upstream.Reply;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The admin, bank and metrics calls the demo makes. It never reads another service's database. */
@Component
public class Backend {

    /** One category as Inventory's summary reports it. */
    public record CategoryView(String id, String name, int total, int available, long held, long sold) {
    }

    /** The waiting room status from the gateway's management endpoint. */
    public record RoomView(boolean open, int rate, long queued, long admitted, boolean soldOut) {
    }

    private final DemoProperties props;
    private final Upstream http;
    private final JsonMapper json;

    public Backend(DemoProperties props, Upstream http, JsonMapper json) {
        this.props = props;
        this.http = http;
        this.json = json;
    }

    public UUID createEvent(String name) throws IOException, InterruptedException {
        String body = json.writeValueAsString(Map.of("name", name));
        JsonNode event = expect(http.post(props.inventoryUrl() + "/admin/events", body, Map.of()), 201, "create the event");
        return UUID.fromString(event.path("id").asString());
    }

    public UUID createCategory(UUID eventId, String name, int total, long price) throws IOException, InterruptedException {
        String body = json.writeValueAsString(Map.of("name", name, "total", total, "price", price));
        JsonNode category = expect(http.post(props.inventoryUrl() + "/admin/events/" + eventId + "/categories", body, Map.of()),
                201, "create category " + name);
        return UUID.fromString(category.path("id").asString());
    }

    /** A reserved category of {@code total} seats in rows of {@code seatsPerRow}, the last row short if need be. */
    public UUID createReservedCategory(UUID eventId, String name, int total, long price, int seatsPerRow)
            throws IOException, InterruptedException {
        Map<String, Object> layout = Map.of("rows", (total + seatsPerRow - 1) / seatsPerRow, "seatsPerRow", seatsPerRow);
        String body = json.writeValueAsString(Map.of("name", name, "total", total, "price", price, "layout", layout));
        JsonNode category = expect(http.post(props.inventoryUrl() + "/admin/events/" + eventId + "/categories", body, Map.of()),
                201, "create category " + name);
        return UUID.fromString(category.path("id").asString());
    }

    /** One letter per seat of a reserved category, row by row: A for available, H for held, S for sold. */
    public String seatStates(UUID eventId, UUID categoryId) throws IOException, InterruptedException {
        JsonNode seats = expect(
                http.get(props.inventoryUrl() + "/events/" + eventId + "/categories/" + categoryId + "/seats", Map.of()),
                200, "read the seats");
        StringBuilder states = new StringBuilder();
        for (JsonNode seat : seats) {
            states.append(seat.path("status").asString().charAt(0));
        }
        return states.toString();
    }

    public List<CategoryView> summary(UUID eventId) throws IOException, InterruptedException {
        JsonNode rows = expect(http.get(props.inventoryUrl() + "/admin/events/" + eventId + "/summary", Map.of()), 200,
                "read the summary");
        return json.readerForListOf(CategoryView.class).readValue(rows);
    }

    public void openRoom(UUID eventId, int rate) throws IOException, InterruptedException {
        expect(http.post(roomUrl(eventId), json.writeValueAsString(Map.of("rate", rate)), Map.of()), 200, "open the waiting room");
    }

    /** Closing a room that is already closed is fine. */
    public void closeRoom(UUID eventId) throws IOException, InterruptedException {
        Reply reply = http.delete(roomUrl(eventId));
        if (reply.status() != 200 && reply.status() != 404) {
            throw new IOException("Closing the waiting room answered " + reply.status() + ": " + reply.body());
        }
    }

    /** Null when the event has no open room. */
    public RoomView roomStatus(UUID eventId) throws IOException, InterruptedException {
        Reply reply = http.get(roomUrl(eventId), Map.of());
        if (reply.status() == 404) {
            return null;
        }
        JsonNode room = expect(reply, 200, "read the waiting room");
        return new RoomView(true, room.path("rate").asInt(), room.path("queued").asLong(), room.path("admitted").asLong(),
                room.path("soldOut").asBoolean());
    }

    /** Every charge the bank holds, by idempotency key (the order id), mapped to its status. */
    public Map<String, String> charges() throws IOException, InterruptedException {
        JsonNode charges = expect(http.get(props.bankUrl() + "/admin/charges", Map.of()), 200, "read the bank charges");
        Map<String, String> byKey = new HashMap<>();
        for (JsonNode charge : charges) {
            byKey.put(charge.path("idempotencyKey").asString(), charge.path("status").asString());
        }
        return byKey;
    }

    /**
     * The metrics of one service, read from /actuator/prometheus. {@code baseUrls} is one address, or one per instance
     * with commas between: their pages are joined, so {@link Prometheus#sum} adds the instances up. An instance that
     * does not answer is left out; it fails only when none answers.
     */
    public Prometheus metrics(String baseUrls) throws IOException, InterruptedException {
        StringBuilder pages = new StringBuilder();
        IOException failure = null;
        for (String baseUrl : baseUrls.split(",")) {
            try {
                Reply reply = http.get(baseUrl.strip() + "/actuator/prometheus", Map.of(), Duration.ofSeconds(3));
                if (reply.status() != 200) {
                    throw new IOException(baseUrl + " metrics answered " + reply.status());
                }
                pages.append(reply.body()).append('\n');
            } catch (IOException e) {
                failure = e;
            }
        }
        if (pages.isEmpty()) {
            throw failure;
        }
        return Prometheus.parse(pages.toString());
    }

    /**
     * The gateway's counters. Each instance counts for itself, so they come from the instances named in demo.metrics,
     * not from the management address, which with two gateways leads to either one.
     */
    public Prometheus gatewayMetrics() throws IOException, InterruptedException {
        return metrics(props.metrics().getOrDefault("gateway", props.managementUrl()));
    }

    private String roomUrl(UUID eventId) {
        return props.managementUrl() + "/actuator/waitingroom/" + eventId;
    }

    private JsonNode expect(Reply reply, int status, String what) throws IOException {
        if (reply.status() != status) {
            throw new IOException("Could not " + what + ": status " + reply.status() + " " + reply.body());
        }
        return json.readTree(reply.body());
    }
}
