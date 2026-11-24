package io.github.felixsimbolon.rebut.inventory.catalog;

import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.Category;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.Event;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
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

    record Available(UUID categoryId, int available, String name) {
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
