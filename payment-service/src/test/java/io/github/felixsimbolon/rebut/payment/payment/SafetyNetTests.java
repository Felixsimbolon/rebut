package io.github.felixsimbolon.rebut.payment.payment;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentRefunded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentUnknown;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class SafetyNetTests extends PaymentTestBase {

    @Autowired
    SafetyNet safetyNet;

    private void insert(UUID order, String status, Instant updatedAt, Instant nextAttemptAt) {
        jdbc.sql("""
                        INSERT INTO payments (order_id, amount, payment_method, hold_expires_at, status, first_unknown_at,
                                              refund_started_at, next_attempt_at, created_at, updated_at)
                        VALUES (:id, :amount, 'tok_ok', :holdExpiresAt, :status, :firstUnknownAt, :refundStartedAt, :next,
                                :updatedAt, :updatedAt)
                        """)
                .param("id", order)
                .param("amount", AMOUNT)
                .param("holdExpiresAt", utc(clock.instant().plus(Duration.ofMinutes(10))))
                .param("status", status)
                .param("firstUnknownAt", status.equals("UNKNOWN") ? utc(updatedAt) : null)
                .param("refundStartedAt", status.equals("REFUND_PENDING") ? utc(updatedAt) : null)
                .param("next", nextAttemptAt == null ? null : utc(nextAttemptAt))
                .param("updatedAt", utc(updatedAt))
                .update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    @Test
    void aPaymentLeftInChargingByACrashIsResolvedByAskingTheBank() {
        UUID order = UUID.randomUUID();
        insert(order, "CHARGING", clock.instant().minus(Duration.ofSeconds(31)), null);
        bank.preload(order, "CHARGED", AMOUNT);

        safetyNet.run();

        awaitEvent(order, PaymentUnknown.class);
        awaitEvent(order, PaymentSucceeded.class);
        assertThat(statusOf(order)).isEqualTo(PaymentStatus.SUCCEEDED);
    }

    @Test
    void aPaymentThatIsOnlyJustChargingIsLeftAlone() {
        UUID order = UUID.randomUUID();
        insert(order, "CHARGING", clock.instant().minus(Duration.ofSeconds(5)), null);

        safetyNet.run();

        assertThat(statusOf(order)).isEqualTo(PaymentStatus.CHARGING);
        assertEventsStayAt(order, 0);
    }

    @Test
    void aStuckChargeTheBankNeverSawEndsAsBankUnavailable() {
        UUID order = UUID.randomUUID();
        insert(order, "CHARGING", clock.instant().minus(Duration.ofMinutes(5)), null);

        safetyNet.run();

        awaitFailed(order, io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed.Reason.BANK_UNAVAILABLE);
    }

    @Test
    void aRecheckJobLostWithACrashIsScheduledAgain() {
        UUID order = UUID.randomUUID();
        insert(order, "UNKNOWN", clock.instant().minus(Duration.ofMinutes(5)), clock.instant().minus(Duration.ofSeconds(61)));
        bank.preload(order, "CHARGED", AMOUNT);

        safetyNet.run();

        awaitEvent(order, PaymentSucceeded.class);
    }

    @Test
    void aRecheckDueRecentlyIsNotScheduledAgain() {
        UUID order = UUID.randomUUID();
        insert(order, "UNKNOWN", clock.instant().minus(Duration.ofMinutes(5)), clock.instant().minus(Duration.ofSeconds(20)));
        bank.preload(order, "CHARGED", AMOUNT);

        safetyNet.run();

        assertEventsStayAt(order, 0);
        assertThat(statusOf(order)).isEqualTo(PaymentStatus.UNKNOWN);
    }

    @Test
    void aRefundJobLostWithACrashIsScheduledAgain() {
        UUID order = UUID.randomUUID();
        insert(order, "REFUND_PENDING", clock.instant().minus(Duration.ofMinutes(5)), clock.instant().minus(Duration.ofSeconds(90)));
        bank.preload(order, "CHARGED", AMOUNT);

        safetyNet.run();

        awaitEvent(order, PaymentRefunded.class);
        assertThat(bank.statusOf(order)).contains("REFUNDED");
    }
}
