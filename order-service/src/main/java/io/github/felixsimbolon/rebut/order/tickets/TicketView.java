package io.github.felixsimbolon.rebut.order.tickets;

import java.time.Instant;
import java.util.UUID;

/**
 * A ticket as its owner sees it. claimExpiresAt is set only while a transfer waits to be claimed, listing only
 * while it is for sale. maxResalePrice is the most it may be listed for.
 */
public record TicketView(UUID ticketId, UUID orderId, UUID eventId, UUID categoryId, String seat, long faceValue,
        TicketStatus status, Instant claimExpiresAt, long maxResalePrice, OwnListing listing) {

    /** reserved: a buyer is paying for it, so it cannot be cancelled now. */
    public record OwnListing(UUID listingId, long price, boolean reserved) {
    }
}
