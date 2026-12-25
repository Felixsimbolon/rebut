package io.github.felixsimbolon.rebut.payment.payment;

import io.github.felixsimbolon.rebut.contracts.payment.Purpose;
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
        Instant updatedAt,
        Purpose purpose) {
}
