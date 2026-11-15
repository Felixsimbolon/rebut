package io.github.felixsimbolon.rebut.order.orders;

import java.time.Instant;
import java.util.UUID;

/** amount is known once the tickets are held; paymentMethod once the buyer asked to pay. */
public record Order(
        UUID id,
        String buyerId,
        UUID categoryId,
        int quantity,
        OrderStatus status,
        Instant holdExpiresAt,
        String failureReason,
        Long amount,
        String paymentMethod) {
}
