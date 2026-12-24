package io.github.felixsimbolon.rebut.order.orders;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * amount, paymentCode, paymentExpiresAt and seats are known once the tickets are held; paymentMethod once the buyer
 * asked to pay. paymentKey is the Idempotency-Key of a pay by code and is never shown. seats are the labels of a
 * reserved category's seats, empty otherwise.
 */
public record Order(
        UUID id,
        String buyerId,
        UUID categoryId,
        int quantity,
        OrderStatus status,
        Instant holdExpiresAt,
        String failureReason,
        Long amount,
        String paymentMethod,
        String paymentCode,
        Instant paymentExpiresAt,
        String paymentKey,
        List<String> seats) {
}
