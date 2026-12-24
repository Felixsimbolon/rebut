package io.github.felixsimbolon.rebut.gateway.waitingroom;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.actuate.endpoint.annotation.DeleteOperation;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.boot.actuate.endpoint.web.WebEndpointResponse;
import org.springframework.boot.actuate.endpoint.web.annotation.WebEndpoint;
import org.springframework.stereotype.Component;

/**
 * Opens, changes and closes a room. It lives on the management port, which is not published, so only someone
 * inside the compose network can use it. There is no login on it for that reason.
 */
@Component
@WebEndpoint(id = "waitingroom")
class WaitingRoomEndpoint {

    private final RoomStore store;
    private final RoomDirectory directory;
    private final RoomMetrics metrics;
    private final InventoryCatalog catalog;
    private final WaitingRoomProperties properties;

    WaitingRoomEndpoint(RoomStore store, RoomDirectory directory, RoomMetrics metrics, InventoryCatalog catalog,
            WaitingRoomProperties properties) {
        this.store = store;
        this.directory = directory;
        this.metrics = metrics;
        this.catalog = catalog;
        this.properties = properties;
    }

    @ReadOperation
    public WebEndpointResponse<Map<String, Object>> status(@Selector String eventId) {
        String event = EventIds.canonical(eventId);
        if (event == null) {
            return error(400, "The event id is not a valid id");
        }
        try {
            Optional<RoomStore.RoomStatus> room = store.status(event);
            return room.<WebEndpointResponse<Map<String, Object>>>map(r -> new WebEndpointResponse<>(describe(event, r)))
                    .orElseGet(() -> error(404, "No open waiting room for event " + event));
        } catch (RoomUnavailable e) {
            return error(503, "Redis is not answering");
        }
    }

    /**
     * Opens the room, or changes the settings of an open one. Settings left out take the defaults from
     * application.yml, except {@code opensAt}, which keeps what the room has.
     */
    @WriteOperation
    public WebEndpointResponse<Map<String, Object>> open(@Selector String eventId, @Nullable Integer rate,
            @Nullable Duration tokenWindow, @Nullable Duration abandonAfter, @Nullable String opensAt,
            @Nullable String mode, @Nullable Integer minRate, @Nullable Integer maxRate, @Nullable Duration targetP95,
            @Nullable Double maxErrorShare) {
        String event = EventIds.canonical(eventId);
        if (event == null) {
            return error(400, "The event id is not a valid id");
        }
        RoomSettings settings;
        try {
            settings = RoomSettings.of(rate, tokenWindow, abandonAfter, opensAt, mode, minRate, maxRate, targetP95,
                    maxErrorShare, properties);
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage());
        }
        List<String> categoryIds;
        try {
            categoryIds = catalog.categories(event).stream().map(InventoryCatalog.Category::id).toList();
        } catch (InventoryCatalog.EventNotFound e) {
            return error(404, "Inventory has no event " + event);
        } catch (InventoryCatalog.Unavailable e) {
            return error(502, "Inventory's category list could not be read: " + e.getMessage());
        }
        if (categoryIds.isEmpty()) {
            return error(409, "The event has no categories, so there is nothing to put behind a room");
        }
        try {
            store.open(event, settings, properties.tick(), categoryIds);
            directory.add(event, categoryIds);
            return status(event);
        } catch (RoomUnavailable e) {
            return error(503, "Redis is not answering");
        }
    }

    @DeleteOperation
    public WebEndpointResponse<Map<String, Object>> close(@Selector String eventId) {
        String event = EventIds.canonical(eventId);
        if (event == null) {
            return error(400, "The event id is not a valid id");
        }
        try {
            if (!store.close(event)) {
                return error(404, "No open waiting room for event " + event);
            }
            directory.remove(event);
            metrics.roomClosed(event);
            return new WebEndpointResponse<>(Map.of("eventId", event, "open", false));
        } catch (RoomUnavailable e) {
            return error(503, "Redis is not answering");
        }
    }

    private static Map<String, Object> describe(String eventId, RoomStore.RoomStatus room) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("eventId", eventId);
        view.put("open", true);
        view.put("mode", room.adaptive() == null ? "FIXED" : "ADAPTIVE");
        view.put("rate", room.rate());
        view.put("tokenWindowSeconds", room.tokenWindowMs() / 1000.0);
        view.put("abandonAfterSeconds", room.abandonMs() / 1000.0);
        view.put("queued", room.queued());
        view.put("admitted", room.admitted());
        view.put("soldOut", room.soldOut());
        if (room.adaptive() != null) {
            view.put("minRate", room.adaptive().minRate());
            view.put("maxRate", room.adaptive().maxRate());
            view.put("targetP95Ms", room.adaptive().targetP95().toMillis());
            view.put("maxErrorShare", room.adaptive().maxErrorShare());
            if (room.lastP95Ms() != null) {
                view.put("lastP95Ms", room.lastP95Ms());
                view.put("lastErrorShare", room.lastErrorShare());
            }
            if (room.lastAdjustAtMs() != null) {
                view.put("lastAdjustedAt", Instant.ofEpochMilli(room.lastAdjustAtMs()).toString());
                view.put("lastDirection", room.lastDirection());
            }
        }
        if (room.opensAtMs() != null) {
            view.put("opensAt", Instant.ofEpochMilli(room.opensAtMs()).toString());
            view.put("lobby", room.lobby());
            view.put("drawn", room.drawSeed() != null);
            view.put("drawCommitment", room.drawCommitment());
            if (room.drawSeed() != null) {
                view.put("drawSeed", room.drawSeed());
                view.put("lobbySize", room.lobbySize());
                view.put("drawnAt", Instant.ofEpochMilli(room.drawnAtMs()).toString());
            }
        }
        return view;
    }

    private static WebEndpointResponse<Map<String, Object>> error(int status, String message) {
        return new WebEndpointResponse<>(Map.of("error", message), status);
    }
}
