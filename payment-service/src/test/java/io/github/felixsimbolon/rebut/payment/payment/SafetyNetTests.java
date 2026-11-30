package io.github.felixsimbolon.rebut.payment.payment;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed.Reason;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentRefunded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentUnknown;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class SafetyNetTests extends PaymentTestBase {

    @Autowired
    SafetyNet safetyNet;

    private void insert(UUID order, String status, Instant updatedAt, Instant nextAttemptAt) {
        insertPayment(order, status, clock.instant().plus(Duration.ofMinutes(10)), updatedAt, nextAttemptAt);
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

        awaitFailed(order, Reason.BANK_UNAVAILABLE);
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

    @Test
    void aChargeRetryJobLostWithACrashIsScheduledAgainAndChargesOnce() {
        UUID order = UUID.randomUUID();
        insert(order, "CHARGE_DEFERRED", clock.instant().minus(Duration.ofMinutes(2)), clock.instant().minus(Duration.ofSeconds(61)));

        safetyNet.run();

        awaitEvent(order, PaymentSucceeded.class);
        assertEventsStayAt(order, 1);
        assertThat(bank.chargeRequests(order)).isEqualTo(1);
    }

    @Test
    void aLostChargeRetryPastTheHoldDeadlineFailsWithoutCallingTheBank() {
        UUID order = UUID.randomUUID();
        insertPayment(order, "CHARGE_DEFERRED", clock.instant().minus(Duration.ofSeconds(1)),
                clock.instant().minus(Duration.ofMinutes(2)), clock.instant().minus(Duration.ofSeconds(61)));

        safetyNet.run();

        awaitFailed(order, Reason.BANK_UNAVAILABLE);
        assertThat(statusOf(order)).isEqualTo(PaymentStatus.FAILED);
        assertThat(bank.allChargeRequests()).isZero();
    }

    /** Long unchanged, but its retry is due only recently: it is waiting, not stuck, and nothing was sent to recheck. */
    @Test
    void aDeferredChargeWaitingForItsRetryIsLeftAlone() {
        UUID order = UUID.randomUUID();
        insert(order, "CHARGE_DEFERRED", clock.instant().minus(Duration.ofMinutes(5)), clock.instant().minus(Duration.ofSeconds(20)));

        safetyNet.run();

        assertEventsStayAt(order, 0);
        assertThat(statusOf(order)).isEqualTo(PaymentStatus.CHARGE_DEFERRED);
        assertThat(bank.lookupRequests(order)).isZero();
        assertThat(bank.chargeRequests(order)).isZero();
    }
}
