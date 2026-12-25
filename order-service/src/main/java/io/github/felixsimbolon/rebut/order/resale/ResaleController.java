package io.github.felixsimbolon.rebut.order.resale;

import io.github.felixsimbolon.rebut.order.EmailShape;
import io.github.felixsimbolon.rebut.order.tickets.Refusal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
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

/** Buying a listing: reserve it, pay, and follow the purchase. The gateway sets X-Buyer-Id from the access token. */
@RestController
class ResaleController {

    /** {@code email} is optional: where the buyer hears that the ticket is theirs. */
    record Reserve(@Size(max = 254) @Pattern(regexp = EmailShape.REGEX) String email) {
    }

    record Pay(@NotBlank String paymentMethod) {
    }

    record ResaleView(UUID resaleId, UUID listingId, ResaleStatus status, long amount, Instant reservedUntil,
            UUID eventId, UUID categoryId, String seat) {
    }

    private final Purchases purchases;

    ResaleController(Purchases purchases) {
        this.purchases = purchases;
    }

    @PostMapping("/listings/{listingId}/reserve")
    ResponseEntity<ResaleView> reserve(@PathVariable UUID listingId,
            @RequestHeader("X-Buyer-Id") @NotBlank String buyerId,
            @RequestHeader("Idempotency-Key") @NotBlank String idempotencyKey,
            @Valid @RequestBody(required = false) Reserve request) {
        Purchases.Reserved reserved = purchases.reserve(listingId, buyerId, idempotencyKey,
                request == null ? null : request.email());
        ResaleView view = view(reserved.purchase());
        return ResponseEntity.status(reserved.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .location(URI.create("/resales/" + view.resaleId()))
                .body(view);
    }

    @GetMapping("/resales")
    List<ResaleView> list(@RequestHeader("X-Buyer-Id") @NotBlank String buyerId) {
        return purchases.recent(buyerId).stream().map(ResaleController::view).toList();
    }

    @GetMapping("/resales/{resaleId}")
    ResaleView get(@PathVariable UUID resaleId, @RequestHeader("X-Buyer-Id") @NotBlank String buyerId) {
        return purchases.find(resaleId, buyerId).map(ResaleController::view)
                .orElseThrow(() -> Refusal.notFound("Resale " + resaleId + " not found"));
    }

    @PostMapping("/resales/{resaleId}/pay")
    ResponseEntity<ResaleView> pay(@PathVariable UUID resaleId, @RequestHeader("X-Buyer-Id") @NotBlank String buyerId,
            @Valid @RequestBody Pay request) {
        return ResponseEntity.accepted()
                .location(URI.create("/resales/" + resaleId))
                .body(view(purchases.pay(resaleId, buyerId, request.paymentMethod())));
    }

    private static ResaleView view(Purchases.Purchase purchase) {
        return new ResaleView(purchase.id(), purchase.listingId(), purchase.status(), purchase.amount(),
                purchase.reservedUntil(), purchase.eventId(), purchase.categoryId(), purchase.seat());
    }
}
