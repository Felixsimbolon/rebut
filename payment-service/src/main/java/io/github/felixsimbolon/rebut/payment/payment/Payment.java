package io.github.felixsimbolon.rebut.payment.payment;

import java.time.Instant;
import java.util.UUID;

public record Payment(
        UUID orderId,
        long amount,
        String paymentMethod,
        Instant holdExpiresAt,
        PaymentStatus status,
        String failureReason,
        Instant firstUnknownAt,
        Instant refundStartedAt,
        Instant nextAttemptAt,
        Instant updatedAt) {
}
