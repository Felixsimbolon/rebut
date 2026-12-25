package io.github.felixsimbolon.rebut.inventory.catalog;

import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.Category;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.Change;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.Details;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.EventListing;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.EventPatch;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.Layout;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.SeatView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@RestController
class CatalogController {

    private static final int MAX_PLACE = 120;
    private static final int MAX_DESCRIPTION = 2000;
    private static final int MAX_ROWS = 100;
    private static final int MAX_SEATS_PER_ROW = 100;
    /** The seat map is drawn as one button per seat, so a category is kept to a size a page can draw. */
    private static final int MAX_SEATS = 2000;

    record CreateEvent(@NotBlank String name, @Size(max = MAX_PLACE) String venue, @Size(max = MAX_PLACE) String city,
            Instant startsAt, @Size(max = MAX_DESCRIPTION) String description) {
    }

    /**
     * With a layout the category is reserved and its total is the number of seats: every seat of the layout, or the
     * total sent, which may leave the last row short. Without a layout total is needed.
     */
    record CreateCategory(@NotBlank String name, @Positive Integer total, @Positive long price,
            @Valid SeatLayout layout) {
    }

    record SeatLayout(@Min(1) @Max(MAX_ROWS) int rows, @Min(1) @Max(MAX_SEATS_PER_ROW) int seatsPerRow,
            @Size(max = 40) @Pattern(regexp = "\\P{Cntrl}*") String section) {
    }

    /** A field left out stays as it is; one that is sent must be usable. */
    record EditCategory(@Pattern(regexp = ".*\\S.*") String name, @Positive Long price, @Positive Integer total) {
    }

    record Available(UUID categoryId, int available, String name, String kind) {
    }

    record Message(String message) {
    }

    /** Refused because of what already exists; the caller gets a plain message to show. */
    static final class Conflict extends RuntimeException {

        Conflict(String message) {
            super(message);
        }
    }

    @ExceptionHandler(Conflict.class)
    ResponseEntity<Message> conflict(Conflict e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new Message(e.getMessage()));
    }

    private final CatalogRepository catalog;
    private final CategoryCache cache;

    CatalogController(CatalogRepository catalog, CategoryCache cache) {
        this.catalog = catalog;
        this.cache = cache;
    }

    @PostMapping("/admin/events")
    ResponseEntity<EventListing> createEvent(@Valid @RequestBody CreateEvent request) {
        EventListing event = catalog.createEvent(request.name(),
                new Details(request.venue(), request.city(), request.startsAt(), request.description()));
        cache.evict(event.id());
        return ResponseEntity.created(URI.create("/events/" + event.id() + "/categories")).body(event);
    }

    @PostMapping("/admin/events/{eventId}/categories")
    ResponseEntity<Category> createCategory(@PathVariable UUID eventId, @Valid @RequestBody CreateCategory request) {
        SeatLayout layout = request.layout();
        if (layout == null && request.total() == null) {
            throw badRequest("Send a total, or a layout for reserved seats");
        }
        int seats = 0;
        if (layout != null) {
            int places = layout.rows() * layout.seatsPerRow();
            seats = request.total() != null ? request.total() : places;
            if (seats > places || seats <= places - layout.seatsPerRow()) {
                throw badRequest("A layout of " + layout.rows() + " rows of " + layout.seatsPerRow() + " holds "
                        + (places - layout.seatsPerRow() + 1) + " to " + places + " seats, not " + seats);
            }
            if (seats > MAX_SEATS) {
                throw badRequest("A reserved category can have at most " + MAX_SEATS + " seats");
            }
        }
        try {
            Category category = layout == null
                    ? catalog.createCategory(eventId, request.name(), request.total(), request.price())
                    : catalog.createReservedCategory(eventId, request.name(), request.price(), new Layout(layout.rows(),
                            layout.seatsPerRow(), layout.section() == null ? "" : layout.section().strip(), seats));
            // The insert has committed (no surrounding transaction), so a reader that misses now sees it.
            cache.evict(eventId);
            return ResponseEntity.created(URI.create("/events/" + eventId + "/categories")).body(category);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Category '" + request.name() + "' already exists for this event");
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Event " + eventId + " not found");
        }
    }

    @GetMapping("/events")
    List<CatalogRepository.EventListing> events() {
        return catalog.events();
    }

    @GetMapping("/events/{eventId}")
    EventListing event(@PathVariable UUID eventId) {
        return catalog.event(eventId).orElseThrow(() -> eventNotFound(eventId));
    }

    @PatchMapping("/admin/events/{eventId}")
    EventListing editEvent(@PathVariable UUID eventId, @RequestBody JsonNode body) {
        EventPatch patch = parsePatch(body);
        EventListing edited = catalog.updateEvent(eventId, patch).orElseThrow(() -> eventNotFound(eventId));
        cache.evict(eventId);
        return edited;
    }

    /**
     * Read by hand because a bound record cannot tell a field that was left out from one sent as null, and null
     * clears a detail.
     */
    private static EventPatch parsePatch(JsonNode body) {
        if (!body.isObject()) {
            throw badRequest("Send a JSON object");
        }
        Change<String> name = null;
        if (body.has("name")) {
            JsonNode node = body.get("name");
            if (!node.isString() || node.stringValue().isBlank()) {
                throw badRequest("The name cannot be empty");
            }
            name = new Change<>(node.stringValue());
        }
        EventPatch patch = new EventPatch(name, text(body, "venue", MAX_PLACE), text(body, "city", MAX_PLACE),
                startsAt(body), text(body, "description", MAX_DESCRIPTION));
        if (patch.isEmpty()) {
            throw badRequest("Send at least one of name, venue, city, startsAt and description");
        }
        return patch;
    }

    private static Change<String> text(JsonNode body, String field, int maxLength) {
        if (!body.has(field)) {
            return null;
        }
        JsonNode node = body.get(field);
        if (node.isNull()) {
            return new Change<>(null);
        }
        if (!node.isString() || node.stringValue().length() > maxLength) {
            throw badRequest("The " + field + " must be text of at most " + maxLength + " characters");
        }
        return new Change<>(node.stringValue());
    }

    private static Change<Instant> startsAt(JsonNode body) {
        if (!body.has("startsAt")) {
            return null;
        }
        JsonNode node = body.get("startsAt");
        if (node.isNull()) {
            return new Change<>(null);
        }
        try {
            if (node.isString()) {
                return new Change<>(Instant.parse(node.stringValue()));
            }
        } catch (DateTimeParseException e) {
            // Falls through to the same message as a value that is not text at all.
        }
        throw badRequest("The startsAt must be an ISO 8601 instant such as 2027-03-01T19:00:00Z");
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException eventNotFound(UUID eventId) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Event " + eventId + " not found");
    }

    @DeleteMapping("/admin/events/{eventId}")
    ResponseEntity<Void> deleteEvent(@PathVariable UUID eventId) {
        boolean deleted;
        try {
            deleted = catalog.deleteEvent(eventId);
        } catch (DataIntegrityViolationException e) {
            throw new Conflict("This event has tickets held or sold, so it cannot be deleted");
        } finally {
            cache.evict(eventId);
        }
        if (!deleted) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Event " + eventId + " not found");
        }
        return ResponseEntity.noContent().build();
    }

    @PatchMapping("/admin/categories/{categoryId}")
    Category editCategory(@PathVariable UUID categoryId, @Valid @RequestBody EditCategory request) {
        if (request.name() == null && request.price() == null && request.total() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Send at least one of name, price and total");
        }
        Optional<CatalogRepository.EditedCategory> edited;
        try {
            edited = catalog.updateCategory(categoryId, request.name(), request.price(), request.total());
        } catch (DuplicateKeyException e) {
            throw new Conflict("Category '" + request.name() + "' already exists for this event");
        }
        if (edited.isPresent()) {
            cache.evict(edited.get().eventId());
            return edited.get().category();
        }
        // The update refuses only when the category is missing or the new total would cut into tickets already taken.
        if (catalog.category(categoryId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Category " + categoryId + " not found");
        }
        if (catalog.category(categoryId).get().reserved()) {
            throw new Conflict("The total of a reserved category is its number of seats and cannot be changed");
        }
        CatalogRepository.Committed committed = catalog.committed(categoryId);
        throw new Conflict("Cannot set the total to " + request.total() + ": " + committed.held() + " tickets are held and "
                + committed.sold() + " are sold, so the total cannot go below " + (committed.held() + committed.sold()));
    }

    @DeleteMapping("/admin/categories/{categoryId}")
    ResponseEntity<Void> deleteCategory(@PathVariable UUID categoryId) {
        Optional<UUID> eventId;
        try {
            eventId = catalog.deleteCategory(categoryId);
        } catch (DataIntegrityViolationException e) {
            throw new Conflict("This category has tickets held or sold, so it cannot be deleted");
        }
        UUID event = eventId.orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Category " + categoryId + " not found"));
        cache.evict(event);
        cache.evictSeatMap(event, categoryId);
        return ResponseEntity.noContent().build();
    }

    /** Straight from the database, never the cache. Under /admin, which the gateway does not route. */
    @GetMapping("/admin/events/{eventId}/summary")
    List<CatalogRepository.Summary> summary(@PathVariable UUID eventId) {
        if (!catalog.eventExists(eventId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Event " + eventId + " not found");
        }
        return catalog.summaryOf(eventId);
    }

    /** For Order's stock counter and Notification's mail text. Straight from the database, and under /admin, which the gateway does not route. */
    @GetMapping("/admin/categories/{categoryId}/available")
    Available available(@PathVariable UUID categoryId) {
        return catalog.category(categoryId)
                .map(category -> new Available(category.id(), category.available(), category.name(), category.kind()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Category " + categoryId + " not found"));
    }

    @GetMapping("/events/{eventId}/categories")
    List<Category> categories(@PathVariable UUID eventId) {
        return cache.getOrLoad(eventId, () -> {
            if (!catalog.eventExists(eventId)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Event " + eventId + " not found");
            }
            return catalog.categoriesOf(eventId);
        });
    }

    /** For the seat map. Cached for a few seconds: a hold always checks the database, never this. */
    @GetMapping("/events/{eventId}/categories/{categoryId}/seats")
    List<SeatView> seats(@PathVariable UUID eventId, @PathVariable UUID categoryId) {
        return cache.seatMap(eventId, categoryId, () -> catalog.seatMap(eventId, categoryId).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Event " + eventId + " has no reserved category " + categoryId)));
    }
}
