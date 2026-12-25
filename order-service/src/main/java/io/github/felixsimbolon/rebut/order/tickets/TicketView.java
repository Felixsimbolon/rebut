package io.github.felixsimbolon.rebut.order.tickets;

import java.time.Instant;
import java.util.UUID;

/** A ticket as its owner sees it. claimExpiresAt is set only while a transfer waits to be claimed. */
public record TicketView(UUID ticketId, UUID orderId, UUID eventId, UUID categoryId, String seat, long faceValue,
        TicketStatus status, Instant claimExpiresAt) {
}
