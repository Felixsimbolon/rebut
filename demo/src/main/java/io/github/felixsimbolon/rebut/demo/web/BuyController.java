package io.github.felixsimbolon.rebut.demo.web;

import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Place;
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

    BuyController(BuyerProxy proxy) {
        this.proxy = proxy;
    }

    @PostMapping("/queue")
    ResponseEntity<String> join(@RequestHeader(VISITOR) String visitor) {
        return Forwarded.call(() -> proxy.join(BuyerProxy.visitorBuyer(visitor)));
    }

    @GetMapping("/queue")
    ResponseEntity<String> queuePlace(@RequestHeader(VISITOR) String visitor) {
        return Forwarded.call(() -> proxy.queuePlace(BuyerProxy.visitorBuyer(visitor)));
    }

    @PostMapping("/orders")
    ResponseEntity<String> place(@RequestHeader(VISITOR) String visitor, @RequestBody Place place) {
        return Forwarded.call(() -> proxy.place(BuyerProxy.visitorBuyer(visitor), place));
    }

    @GetMapping("/orders/{orderId}")
    ResponseEntity<String> order(@RequestHeader(VISITOR) String visitor, @PathVariable UUID orderId) {
        return Forwarded.call(() -> proxy.order(BuyerProxy.visitorBuyer(visitor), orderId));
    }

    @PostMapping("/orders/{orderId}/pay")
    ResponseEntity<String> pay(@RequestHeader(VISITOR) String visitor, @PathVariable UUID orderId, @RequestBody Pay pay) {
        return Forwarded.call(() -> proxy.pay(BuyerProxy.visitorBuyer(visitor), orderId, pay.card()));
    }

    @GetMapping("/events")
    ResponseEntity<String> events(@RequestHeader(VISITOR) String visitor) {
        return Forwarded.call(() -> proxy.events(BuyerProxy.visitorBuyer(visitor)));
    }

    @GetMapping("/events/{eventId}")
    ResponseEntity<String> event(@RequestHeader(VISITOR) String visitor, @PathVariable UUID eventId) {
        return Forwarded.call(() -> proxy.event(BuyerProxy.visitorBuyer(visitor), eventId));
    }

    @GetMapping("/events/{eventId}/categories")
    ResponseEntity<String> categories(@RequestHeader(VISITOR) String visitor, @PathVariable UUID eventId) {
        return Forwarded.call(() -> proxy.categories(BuyerProxy.visitorBuyer(visitor), eventId));
    }

    @PostMapping("/events/{eventId}/queue")
    ResponseEntity<String> joinEvent(@RequestHeader(VISITOR) String visitor, @PathVariable UUID eventId) {
        return Forwarded.call(() -> proxy.join(BuyerProxy.visitorBuyer(visitor), eventId));
    }

    @GetMapping("/events/{eventId}/queue")
    ResponseEntity<String> queuePlaceOfEvent(@RequestHeader(VISITOR) String visitor, @PathVariable UUID eventId) {
        return Forwarded.call(() -> proxy.queuePlace(BuyerProxy.visitorBuyer(visitor), eventId));
    }

    @PostMapping("/events/{eventId}/orders")
    ResponseEntity<String> placeInEvent(@RequestHeader(VISITOR) String visitor, @PathVariable UUID eventId,
            @RequestBody Place place) {
        return Forwarded.call(() -> proxy.place(BuyerProxy.visitorBuyer(visitor), eventId, place));
    }

    @GetMapping("/orders")
    ResponseEntity<String> orders(@RequestHeader(VISITOR) String visitor) {
        return Forwarded.call(() -> proxy.orders(BuyerProxy.visitorBuyer(visitor)));
    }

    @PostMapping("/orders/{orderId}/cancel")
    ResponseEntity<String> cancel(@RequestHeader(VISITOR) String visitor, @PathVariable UUID orderId) {
        return Forwarded.call(() -> proxy.cancel(BuyerProxy.visitorBuyer(visitor), orderId));
    }
}
