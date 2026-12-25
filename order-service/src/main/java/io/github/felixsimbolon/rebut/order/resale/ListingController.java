package io.github.felixsimbolon.rebut.order.resale;

import io.github.felixsimbolon.rebut.order.tickets.TicketView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ListingController {

    /** The same loose shape check as for orders: the mail server is the judge of whether an address exists. */
    static final String EMAIL_SHAPE = "[^@\\s]+@[^@\\s]+\\.[^@\\s]+";

    /** {@code email} is optional: where the seller hears that the ticket was sold and paid for. */
    record NewListing(@NotNull @Positive Long price,
            @Size(max = 254) @Pattern(regexp = EMAIL_SHAPE) String email) {
    }

    private final Listings listings;

    ListingController(Listings listings) {
        this.listings = listings;
    }

    @PostMapping("/tickets/{ticketId}/listing")
    ResponseEntity<TicketView> list(@PathVariable UUID ticketId, @RequestHeader("X-Buyer-Id") @NotBlank String buyerId,
            @Valid @RequestBody NewListing request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(listings.list(ticketId, buyerId, request.price(), request.email()));
    }

    @PostMapping("/tickets/{ticketId}/listing/cancel")
    TicketView cancel(@PathVariable UUID ticketId, @RequestHeader("X-Buyer-Id") @NotBlank String buyerId) {
        return listings.cancel(ticketId, buyerId);
    }

    /** Public, like the event pages it belongs to. */
    @GetMapping("/events/{eventId}/listings")
    List<Listings.Offer> onSale(@PathVariable UUID eventId) {
        return listings.onSale(eventId);
    }
}
