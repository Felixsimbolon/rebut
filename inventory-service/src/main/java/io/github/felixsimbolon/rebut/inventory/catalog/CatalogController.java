package io.github.felixsimbolon.rebut.inventory.catalog;

import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.Category;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.Event;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.net.URI;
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

@RestController
class CatalogController {

    record CreateEvent(@NotBlank String name) {
    }

    record CreateCategory(@NotBlank String name, @Positive int total, @Positive long price) {
    }

    record RenameEvent(@NotBlank String name) {
    }

    /** A field left out stays as it is; one that is sent must be usable. */
    record EditCategory(@Pattern(regexp = ".*\\S.*") String name, @Positive Long price, @Positive Integer total) {
    }

    record Available(UUID categoryId, int available, String name) {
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
    ResponseEntity<Event> createEvent(@Valid @RequestBody CreateEvent request) {
        Event event = catalog.createEvent(request.name());
        cache.evict(event.id());
        return ResponseEntity.created(URI.create("/events/" + event.id() + "/categories")).body(event);
    }

    @PostMapping("/admin/events/{eventId}/categories")
    ResponseEntity<Category> createCategory(@PathVariable UUID eventId, @Valid @RequestBody CreateCategory request) {
        try {
            Category category = catalog.createCategory(eventId, request.name(), request.total(), request.price());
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

    @PatchMapping("/admin/events/{eventId}")
    CatalogRepository.EventListing renameEvent(@PathVariable UUID eventId, @Valid @RequestBody RenameEvent request) {
        CatalogRepository.EventListing renamed = catalog.renameEvent(eventId, request.name())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Event " + eventId + " not found"));
        cache.evict(eventId);
        return renamed;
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
                .map(category -> new Available(category.id(), category.available(), category.name()))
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
}
