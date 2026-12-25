package io.github.felixsimbolon.rebut.order.tickets;

import io.github.felixsimbolon.rebut.order.EmailShape;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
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

/** A buyer's tickets. The gateway sets X-Buyer-Id from the access token. */
@RestController
class TicketController {

    /** {@code email} is optional: where the new owner hears that the ticket is theirs. */
    record ClaimCode(@NotBlank @Size(max = 64) String code,
            @Size(max = 254) @Pattern(regexp = EmailShape.REGEX) String email) {
    }

    record Started(UUID ticketId, String claimCode, Instant claimExpiresAt) {
    }

    private final Tickets tickets;

    TicketController(Tickets tickets) {
        this.tickets = tickets;
    }

    @GetMapping("/tickets")
    List<TicketView> list(@RequestHeader("X-Buyer-Id") @NotBlank String buyerId) {
        return tickets.ownedBy(buyerId);
    }

    @PostMapping("/tickets/{ticketId}/transfer")
    ResponseEntity<Started> startTransfer(@PathVariable UUID ticketId,
            @RequestHeader("X-Buyer-Id") @NotBlank String buyerId) {
        Tickets.Claim claim = tickets.startTransfer(ticketId, buyerId);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new Started(claim.ticketId(), claim.code(), claim.expiresAt()));
    }

    @PostMapping("/tickets/{ticketId}/transfer/cancel")
    TicketView cancelTransfer(@PathVariable UUID ticketId, @RequestHeader("X-Buyer-Id") @NotBlank String buyerId) {
        return tickets.cancelTransfer(ticketId, buyerId);
    }

    @PostMapping("/tickets/claim")
    TicketView claim(@RequestHeader("X-Buyer-Id") @NotBlank String buyerId, @Valid @RequestBody ClaimCode request) {
        return tickets.claim(request.code(), buyerId, request.email());
    }
}
