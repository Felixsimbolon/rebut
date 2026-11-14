package io.github.felixsimbolon.rebut.inventory.hold;

import java.time.Instant;
import java.util.UUID;

/** expiresAt is null only for a REJECTED hold. */
public record Hold(UUID orderId, UUID categoryId, int quantity, HoldStatus status, Instant expiresAt) {
}
