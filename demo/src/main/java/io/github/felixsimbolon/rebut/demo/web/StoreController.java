package io.github.felixsimbolon.rebut.demo.web;

import io.github.felixsimbolon.rebut.demo.account.AccountPrincipal;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Place;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The store's calls. Reading events is open and counted against the tab's visitor id; everything that orders or pays
 * needs a login and goes to the gateway as the account's own buyer id, so the orders follow the person to any device.
 * The load test page keeps its tab-scoped /api/buy calls.
 */
@RestController
@RequestMapping("/api/store")
class StoreController {

    record Pay(String card) {
    }

    private static final String VISITOR = "X-Visitor-Id";

    private final BuyerProxy proxy;

    StoreController(BuyerProxy proxy) {
        this.proxy = proxy;
    }

    @GetMapping("/events")
    ResponseEntity<String> events(@AuthenticationPrincipal AccountPrincipal who,
            @RequestHeader(value = VISITOR, required = false) String visitor) {
        return Forwarded.call(() -> proxy.events(reader(who, visitor)));
    }

    @GetMapping("/events/{eventId}")
    ResponseEntity<String> event(@AuthenticationPrincipal AccountPrincipal who,
            @RequestHeader(value = VISITOR, required = false) String visitor, @PathVariable UUID eventId) {
        return Forwarded.call(() -> proxy.event(reader(who, visitor), eventId));
    }

    @GetMapping("/events/{eventId}/categories")
    ResponseEntity<String> categories(@AuthenticationPrincipal AccountPrincipal who,
            @RequestHeader(value = VISITOR, required = false) String visitor, @PathVariable UUID eventId) {
        return Forwarded.call(() -> proxy.categories(reader(who, visitor), eventId));
    }

    @PostMapping("/events/{eventId}/queue")
    ResponseEntity<String> join(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID eventId) {
        return Forwarded.call(() -> proxy.join(buyer(who), eventId));
    }

    @GetMapping("/events/{eventId}/queue")
    ResponseEntity<String> queuePlace(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID eventId) {
        return Forwarded.call(() -> proxy.queuePlace(buyer(who), eventId));
    }

    @PostMapping("/events/{eventId}/orders")
    ResponseEntity<String> place(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID eventId,
            @RequestBody Place place) {
        return Forwarded.call(() -> proxy.place(buyer(who), eventId, place));
    }

    @GetMapping("/orders")
    ResponseEntity<String> orders(@AuthenticationPrincipal AccountPrincipal who) {
        return Forwarded.call(() -> proxy.orders(buyer(who)));
    }

    @GetMapping("/orders/{orderId}")
    ResponseEntity<String> order(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID orderId) {
        return Forwarded.call(() -> proxy.order(buyer(who), orderId));
    }

    @PostMapping("/orders/{orderId}/pay")
    ResponseEntity<String> pay(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID orderId, @RequestBody Pay pay) {
        return Forwarded.call(() -> proxy.pay(buyer(who), orderId, pay.card()));
    }

    @PostMapping("/orders/{orderId}/cancel")
    ResponseEntity<String> cancel(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID orderId) {
        return Forwarded.call(() -> proxy.cancel(buyer(who), orderId));
    }

    /** The security rules already refuse an anonymous caller; this keeps a missing login from becoming a null pointer. */
    private static String buyer(AccountPrincipal who) {
        if (who == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Log in to do this.");
        }
        return who.buyerId();
    }

    private static String reader(AccountPrincipal who, String visitor) {
        return who != null ? who.buyerId() : BuyerProxy.visitorBuyer(visitor);
    }
}
