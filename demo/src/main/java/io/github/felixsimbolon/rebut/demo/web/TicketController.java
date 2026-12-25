package io.github.felixsimbolon.rebut.demo.web;

import io.github.felixsimbolon.rebut.demo.account.AccountPrincipal;
import io.github.felixsimbolon.rebut.demo.buy.Buyer;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy;
import io.github.felixsimbolon.rebut.demo.buy.TicketProxy;
import jakarta.servlet.http.HttpServletRequest;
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
 * The store's My tickets and resale calls. Reading what is on sale is open; the rest needs a login. Emails about a
 * claim, a listing or a purchase go to the account's own address when it has one.
 */
@RestController
@RequestMapping("/api/store")
class TicketController {

    record Claim(String code) {
    }

    record NewListing(Long price) {
    }

    record Reserve(String idempotencyKey) {
    }

    record Pay(String card) {
    }

    private final TicketProxy proxy;

    TicketController(TicketProxy proxy) {
        this.proxy = proxy;
    }

    @GetMapping("/events/{eventId}/listings")
    ResponseEntity<String> listings(@AuthenticationPrincipal AccountPrincipal who,
            @RequestHeader(value = "X-Visitor-Id", required = false) String visitor, @PathVariable UUID eventId,
            HttpServletRequest request) {
        return Forwarded.call(() -> {
            // A visitor without a login still has to name their tab, as for every other open read.
            if (who == null) {
                BuyerProxy.visitorBuyer(visitor);
            }
            return proxy.listings(request.getRemoteAddr(), eventId);
        });
    }

    @GetMapping("/tickets")
    ResponseEntity<String> tickets(@AuthenticationPrincipal AccountPrincipal who) {
        return Forwarded.call(() -> proxy.tickets(buyer(who)));
    }

    @PostMapping("/tickets/{ticketId}/transfer")
    ResponseEntity<String> startTransfer(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID ticketId) {
        return Forwarded.call(() -> proxy.startTransfer(buyer(who), ticketId));
    }

    @PostMapping("/tickets/{ticketId}/transfer/cancel")
    ResponseEntity<String> cancelTransfer(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID ticketId) {
        return Forwarded.call(() -> proxy.cancelTransfer(buyer(who), ticketId));
    }

    @PostMapping("/tickets/claim")
    ResponseEntity<String> claim(@AuthenticationPrincipal AccountPrincipal who, @RequestBody Claim claim) {
        return Forwarded.call(() -> proxy.claim(buyer(who), claim.code(), who.email()));
    }

    @PostMapping("/tickets/{ticketId}/listing")
    ResponseEntity<String> list(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID ticketId,
            @RequestBody NewListing listing) {
        return Forwarded.call(() -> proxy.list(buyer(who), ticketId, listing.price(), who.email()));
    }

    @PostMapping("/tickets/{ticketId}/listing/cancel")
    ResponseEntity<String> cancelListing(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID ticketId) {
        return Forwarded.call(() -> proxy.cancelListing(buyer(who), ticketId));
    }

    @PostMapping("/listings/{listingId}/reserve")
    ResponseEntity<String> reserve(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID listingId,
            @RequestBody Reserve reserve) {
        return Forwarded.call(() -> proxy.reserve(buyer(who), listingId, reserve.idempotencyKey(), who.email()));
    }

    @GetMapping("/resales")
    ResponseEntity<String> resales(@AuthenticationPrincipal AccountPrincipal who) {
        return Forwarded.call(() -> proxy.resales(buyer(who)));
    }

    @GetMapping("/resales/{resaleId}")
    ResponseEntity<String> resale(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID resaleId) {
        return Forwarded.call(() -> proxy.resale(buyer(who), resaleId));
    }

    @PostMapping("/resales/{resaleId}/pay")
    ResponseEntity<String> pay(@AuthenticationPrincipal AccountPrincipal who, @PathVariable UUID resaleId,
            @RequestBody Pay pay) {
        return Forwarded.call(() -> proxy.pay(buyer(who), resaleId, pay.card()));
    }

    /** The security rules already refuse an anonymous caller; this keeps a missing login from becoming a null pointer. */
    private static Buyer buyer(AccountPrincipal who) {
        if (who == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Log in to do this.");
        }
        return new Buyer(who.buyerId(), who.tokens());
    }
}
