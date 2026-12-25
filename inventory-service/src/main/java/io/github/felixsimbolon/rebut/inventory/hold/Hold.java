package io.github.felixsimbolon.rebut.inventory.hold;

import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected.Reason;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * expiresAt is null only for a REJECTED hold, and rejection is set only on one. seats are the labels of the seats
 * the hold has, empty for a general category and once the seats have gone back on sale.
 */
public record Hold(UUID orderId, UUID categoryId, int quantity, HoldStatus status, Instant expiresAt,
        Reason rejection, List<String> seats) {
}
