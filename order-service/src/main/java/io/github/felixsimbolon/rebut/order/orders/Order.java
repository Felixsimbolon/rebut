package io.github.felixsimbolon.rebut.order.orders;

import java.time.Instant;
import java.util.UUID;

public record Order(
        UUID id,
        String buyerId,
        UUID categoryId,
        int quantity,
        OrderStatus status,
        Instant holdExpiresAt,
        String failureReason) {
}
