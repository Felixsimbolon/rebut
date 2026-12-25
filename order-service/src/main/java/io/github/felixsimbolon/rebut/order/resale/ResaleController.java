package io.github.felixsimbolon.rebut.order.resale;

import io.github.felixsimbolon.rebut.order.EmailShape;
import io.github.felixsimbolon.rebut.order.tickets.Refusal;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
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
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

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
    private final JsonMapper json;
    private final Validator validator;

    ResaleController(Purchases purchases, JsonMapper json, Validator validator) {
        this.purchases = purchases;
        this.json = json;
        this.validator = validator;
    }

    @PostMapping("/listings/{listingId}/reserve")
    ResponseEntity<ResaleView> reserve(@PathVariable UUID listingId,
            @RequestHeader("X-Buyer-Id") @NotBlank String buyerId,
            @RequestHeader("Idempotency-Key") @NotBlank String idempotencyKey,
            @RequestBody(required = false) String body) {
        Purchases.Reserved reserved = purchases.reserve(listingId, buyerId, idempotencyKey, emailIn(body));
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

    /**
     * The body is taken as text because some clients name a form type on a POST with nothing in it, and a typed body
     * would answer them 415.
     */
    private String emailIn(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        Reserve request;
        try {
            request = json.readValue(body, Reserve.class);
        } catch (JacksonException e) {
            throw Refusal.badRequest("Send no body, or JSON with an email.");
        }
        if (request == null) {
            return null;
        }
        if (!validator.validate(request).isEmpty()) {
            throw Refusal.badRequest("That email address does not look right.");
        }
        return request.email();
    }

    private static ResaleView view(Purchases.Purchase purchase) {
        return new ResaleView(purchase.id(), purchase.listingId(), purchase.status(), purchase.amount(),
                purchase.reservedUntil(), purchase.eventId(), purchase.categoryId(), purchase.seat());
    }
}
