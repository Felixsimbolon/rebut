package io.github.felixsimbolon.rebut.demo.web;

import io.github.felixsimbolon.rebut.demo.admin.AdminProxy;
import io.github.felixsimbolon.rebut.demo.admin.AdminProxy.Layout;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

/** The Manage events page's endpoints. SecurityConfig lets only an ADMIN account reach them. */
@RestController
@RequestMapping("/api/admin")
class AdminController {

    record NewCategory(String name, Integer total, Long price, Layout layout) {
    }

    record CategoryChange(String name, Long price, Integer total) {
    }

    record Room(Boolean open, Integer rate, String opensAt, Boolean adaptive, Integer minRate, Integer maxRate,
            Long targetP95Ms) {

        AdminProxy.RoomRequest request() {
            return new AdminProxy.RoomRequest(rate, opensAt, Boolean.TRUE.equals(adaptive), minRate, maxRate,
                    targetP95Ms);
        }
    }

    private final AdminProxy proxy;

    AdminController(AdminProxy proxy) {
        this.proxy = proxy;
    }

    @GetMapping("/events")
    ResponseEntity<String> events(HttpServletRequest request) {
        return Forwarded.call(() -> proxy.events(request.getRemoteAddr()));
    }

    @PostMapping("/events")
    ResponseEntity<String> createEvent(@RequestBody JsonNode body) {
        String name = body.path("name").isString() ? body.path("name").stringValue() : null;
        return Forwarded.call(() -> proxy.createEvent(name, body));
    }

    /** The raw body goes on, so a detail sent as null (clear it) differs from one left out (keep it). */
    @PatchMapping("/events/{eventId}")
    ResponseEntity<String> editEvent(@PathVariable UUID eventId, @RequestBody JsonNode body) {
        return Forwarded.call(() -> proxy.editEvent(eventId, body));
    }

    @DeleteMapping("/events/{eventId}")
    ResponseEntity<String> deleteEvent(@PathVariable UUID eventId) {
        return Forwarded.call(() -> proxy.deleteEvent(eventId));
    }

    @GetMapping("/events/{eventId}/categories")
    ResponseEntity<String> categories(@PathVariable UUID eventId, HttpServletRequest request) {
        return Forwarded.call(() -> proxy.categories(request.getRemoteAddr(), eventId));
    }

    @GetMapping("/events/{eventId}/summary")
    ResponseEntity<String> summary(@PathVariable UUID eventId) {
        return Forwarded.call(() -> proxy.summary(eventId));
    }

    @PostMapping("/events/{eventId}/categories")
    ResponseEntity<String> createCategory(@PathVariable UUID eventId, @RequestBody NewCategory body) {
        return Forwarded.call(
                () -> proxy.createCategory(eventId, body.name(), body.total(), body.price(), body.layout()));
    }

    @PatchMapping("/categories/{categoryId}")
    ResponseEntity<String> updateCategory(@PathVariable UUID categoryId, @RequestBody CategoryChange body) {
        return Forwarded.call(() -> proxy.updateCategory(categoryId, body.name(), body.price(), body.total()));
    }

    @DeleteMapping("/categories/{categoryId}")
    ResponseEntity<String> deleteCategory(@PathVariable UUID categoryId) {
        return Forwarded.call(() -> proxy.deleteCategory(categoryId));
    }

    @GetMapping("/events/{eventId}/room")
    ResponseEntity<String> room(@PathVariable UUID eventId) {
        return Forwarded.call(() -> proxy.room(eventId));
    }

    /** With open true and a rate this opens the room or changes its settings; with open false it closes it. */
    @PutMapping("/events/{eventId}/room")
    ResponseEntity<String> setRoom(@PathVariable UUID eventId, @RequestBody Room body) {
        if (body.open() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Send open as true or false");
        }
        return Forwarded.call(() -> body.open() ? proxy.openRoom(eventId, body.request()) : proxy.closeRoom(eventId));
    }
}
