package io.github.felixsimbolon.rebut.demo.web;

import io.github.felixsimbolon.rebut.demo.buy.Buyer;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Place;
import io.github.felixsimbolon.rebut.demo.identity.SimTokens;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The Buy it yourself panel and the store: each browser tab sends its own id in X-Visitor-Id. */
@RestController
@RequestMapping("/api/buy")
class BuyController {

    record Pay(String card) {
    }

    private static final String VISITOR = "X-Visitor-Id";

    private final BuyerProxy proxy;
    private final SimTokens tokens;

    BuyController(BuyerProxy proxy, SimTokens tokens) {
        this.proxy = proxy;
        this.tokens = tokens;
    }

    private Buyer buyer(String visitor) {
        String id = BuyerProxy.visitorBuyer(visitor);
        return new Buyer(id, tokens.of(id));
    }

    /** The public reads need no token, only the address they are counted against; a bad tab id is still refused. */
    private static String reader(String visitor, HttpServletRequest request) {
        BuyerProxy.visitorBuyer(visitor);
        return request.getRemoteAddr();
    }

    @PostMapping("/queue")
    ResponseEntity<String> join(@RequestHeader(VISITOR) String visitor) {
        return Forwarded.call(() -> proxy.join(buyer(visitor)));
    }

    @GetMapping("/queue")
    ResponseEntity<String> queuePlace(@RequestHeader(VISITOR) String visitor) {
        return Forwarded.call(() -> proxy.queuePlace(buyer(visitor)));
    }

    @PostMapping("/orders")
    ResponseEntity<String> place(@RequestHeader(VISITOR) String visitor, @RequestBody Place place) {
        return Forwarded.call(() -> proxy.place(buyer(visitor), place));
    }

    @GetMapping("/orders/{orderId}")
    ResponseEntity<String> order(@RequestHeader(VISITOR) String visitor, @PathVariable UUID orderId) {
        return Forwarded.call(() -> proxy.order(buyer(visitor), orderId));
    }

    @PostMapping("/orders/{orderId}/pay")
    ResponseEntity<String> pay(@RequestHeader(VISITOR) String visitor, @PathVariable UUID orderId, @RequestBody Pay pay) {
        return Forwarded.call(() -> proxy.pay(buyer(visitor), orderId, pay.card()));
    }

    @GetMapping("/events")
    ResponseEntity<String> events(@RequestHeader(VISITOR) String visitor, HttpServletRequest request) {
        return Forwarded.call(() -> proxy.events(reader(visitor, request)));
    }

    @GetMapping("/events/{eventId}")
    ResponseEntity<String> event(@RequestHeader(VISITOR) String visitor, @PathVariable UUID eventId,
            HttpServletRequest request) {
        return Forwarded.call(() -> proxy.event(reader(visitor, request), eventId));
    }

    @GetMapping("/events/{eventId}/categories")
    ResponseEntity<String> categories(@RequestHeader(VISITOR) String visitor, @PathVariable UUID eventId,
            HttpServletRequest request) {
        return Forwarded.call(() -> proxy.categories(reader(visitor, request), eventId));
    }

    @GetMapping("/events/{eventId}/categories/{categoryId}/seats")
    ResponseEntity<String> seats(@RequestHeader(VISITOR) String visitor, @PathVariable UUID eventId,
            @PathVariable UUID categoryId, HttpServletRequest request) {
        return Forwarded.call(() -> proxy.seats(reader(visitor, request), eventId, categoryId));
    }

    @PostMapping("/events/{eventId}/queue")
    ResponseEntity<String> joinEvent(@RequestHeader(VISITOR) String visitor, @PathVariable UUID eventId) {
        return Forwarded.call(() -> proxy.join(buyer(visitor), eventId));
    }

    @GetMapping("/events/{eventId}/queue")
    ResponseEntity<String> queuePlaceOfEvent(@RequestHeader(VISITOR) String visitor, @PathVariable UUID eventId) {
        return Forwarded.call(() -> proxy.queuePlace(buyer(visitor), eventId));
    }

    @PostMapping("/events/{eventId}/orders")
    ResponseEntity<String> placeInEvent(@RequestHeader(VISITOR) String visitor, @PathVariable UUID eventId,
            @RequestBody Place place) {
        return Forwarded.call(() -> proxy.place(buyer(visitor), eventId, place));
    }

    @GetMapping("/orders")
    ResponseEntity<String> orders(@RequestHeader(VISITOR) String visitor) {
        return Forwarded.call(() -> proxy.orders(buyer(visitor)));
    }

    @PostMapping("/orders/{orderId}/cancel")
    ResponseEntity<String> cancel(@RequestHeader(VISITOR) String visitor, @PathVariable UUID orderId) {
        return Forwarded.call(() -> proxy.cancel(buyer(visitor), orderId));
    }
}
