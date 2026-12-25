package io.github.felixsimbolon.rebut.demo.web;

import io.github.felixsimbolon.rebut.demo.account.AccountPrincipal;
import io.github.felixsimbolon.rebut.demo.buy.Buyer;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Place;
import io.github.felixsimbolon.rebut.demo.buy.StreamRelay;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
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
 * The store's calls. Reading events is open and counted against the browser's address; everything that orders or pays
 * needs a login and goes to the gateway with the account's own token, so the orders follow the person to any device.
 * The load test page keeps its tab-scoped /api/buy calls.
 */
@RestController
@RequestMapping("/api/store")
class StoreController {

    record Pay(String card) {
    }

    private static final String VISITOR = "X-Visitor-Id";
    private static final String LAST_EVENT = "Last-Event-ID";

    private final BuyerProxy proxy;
    private final StreamRelay streams;

    StoreController(BuyerProxy proxy, StreamRelay streams) {
        this.proxy = proxy;
        this.streams = streams;
    }

    @GetMapping("/events")
    ResponseEntity<String> events(@AuthenticationPrincipal AccountPrincipal who,
            @RequestHeader(value = VISITOR, required = false) String visitor, HttpServletRequest request) {
        return Forwarded.call(() -> proxy.events(reader(who, visitor, request)));
    }

    @GetMapping("/events/{eventId}")
    ResponseEntity<String> event(@AuthenticationPrincipal AccountPrincipal who,
            @RequestHeader(value = VISITOR, required = false) String visitor, @PathVariable UUID eventId,
            HttpServletRequest request) {
        return Forwarded.call(() -> proxy.event(reader(who, visitor, request), eventId));
    }

    @GetMapping("/events/{eventId}/categories")
    ResponseEntity<String> categories(@AuthenticationPrincipal AccountPrincipal who,
            @RequestHeader(value = VISITOR, required = false) String visitor, @PathVariable UUID eventId,
            HttpServletRequest request) {
        return Forwarded.call(() -> proxy.categories(reader(who, visitor, request), eventId));
    }

    @GetMapping("/events/{eventId}/categories/{categoryId}/seats")
    ResponseEntity<String> seats(@AuthenticationPrincipal AccountPrincipal who,
            @RequestHeader(value = VISITOR, required = false) String visitor, @PathVariable UUID eventId,
            @PathVariable UUID categoryId, HttpServletRequest request) {
        return Forwarded.call(() -> proxy.seats(reader(who, visitor, request), eventId, categoryId));
    }

    @PostMapping("/events/{eventId}/queue")
    ResponseEntity<String> join(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID eventId) {
        return Forwarded.call(() -> proxy.join(buyer(who), eventId));
    }

    @GetMapping("/events/{eventId}/queue")
    ResponseEntity<String> queuePlace(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID eventId) {
        return Forwarded.call(() -> proxy.queuePlace(buyer(who), eventId));
    }

    /** Server-Sent Events from the gateway: what the poll above answers, now and then each change. */
    @GetMapping("/events/{eventId}/queue/stream")
    void queueStream(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID eventId,
            @RequestHeader(value = LAST_EVENT, required = false) String lastEventId, HttpServletResponse response)
            throws IOException, InterruptedException {
        streams.queue(buyer(who), eventId, lastEventId, response);
    }

    /** Open like the events themselves: a draw is there for anyone to check, and a login only marks their own entry. */
    @GetMapping("/events/{eventId}/queue/draw")
    ResponseEntity<String> draw(@AuthenticationPrincipal AccountPrincipal who,
            @RequestHeader(value = VISITOR, required = false) String visitor, @PathVariable UUID eventId,
            HttpServletRequest request) {
        return Forwarded.call(() -> who == null
                ? proxy.draw(reader(who, visitor, request), eventId)
                : proxy.draw(buyer(who), eventId));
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

    /** Server-Sent Events from the gateway: the order's status now and then each change. */
    @GetMapping("/orders/{orderId}/stream")
    void orderStream(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID orderId,
            @RequestHeader(value = LAST_EVENT, required = false) String lastEventId, HttpServletResponse response)
            throws IOException, InterruptedException {
        streams.order(buyer(who), orderId, lastEventId, response);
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
    private static Buyer buyer(AccountPrincipal who) {
        if (who == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Log in to do this.");
        }
        return new Buyer(who.buyerId(), who.tokens());
    }

    /** The address the read is counted against. A visitor without a login still has to name their tab. */
    private static String reader(AccountPrincipal who, String visitor, HttpServletRequest request) {
        if (who == null) {
            BuyerProxy.visitorBuyer(visitor);
        }
        return request.getRemoteAddr();
    }
}
