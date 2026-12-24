package io.github.felixsimbolon.rebut.payment.payment;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.ChargePayment;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed.Reason;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentUnknown;
import io.github.felixsimbolon.rebut.payment.StubBank.Behaviour;
import io.github.felixsimbolon.rebut.payment.jobs.JobKind;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A charge the circuit breaker refused sent nothing to the bank, so it is tried again until the hold deadline. */
class ChargeRetryTests extends PaymentTestBase {

    @Test
    void aChargeTheCircuitRefusedIsChargedOnceWhenTheCircuitCloses() {
        circuitBreaker.transitionToOpenState();
        UUID order = UUID.randomUUID();

        send(charge(order, TOKEN_OK));

        awaitStatus(order, PaymentStatus.CHARGE_DEFERRED);
        assertThat(bank.chargeRequests(order)).isZero();
        assertThat(eventsFor(order)).isEmpty();

        circuitBreaker.transitionToClosedState();

        awaitEvent(order, PaymentSucceeded.class);
        assertEventsStayAt(order, 1);
        assertThat(bank.chargeRequests(order)).isEqualTo(1);
        assertThat(bank.statusOf(order)).contains("CHARGED");
        Payment payment = payments.find(order).orElseThrow();
        assertThat(payment.status()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(payment.nextAttemptAt()).isNull();
    }

    @Test
    void aRefusedChargeWhoseRetryWouldLandAfterTheDeadlineFailsAtOnce() {
        circuitBreaker.transitionToOpenState();
        UUID order = UUID.randomUUID();
        ChargePayment command = new ChargePayment(UUID.randomUUID(), order, AMOUNT, TOKEN_OK,
                clock.instant().plus(Duration.ofMillis(100)));

        send(command);

        awaitFailed(order, Reason.BANK_UNAVAILABLE);
        assertThat(statusOf(order)).isEqualTo(PaymentStatus.FAILED);
        assertEventsStayAt(order, 1);
        assertThat(bank.allChargeRequests()).isZero();
    }

    /** The circuit is closed and the bank would answer, so only the deadline check stands between the job and a charge. */
    @Test
    void aRetryThatFindsTheDeadlinePassedFailsWithoutCallingTheBank() {
        UUID order = UUID.randomUUID();
        insertPayment(order, "CHARGE_DEFERRED", clock.instant().minus(Duration.ofSeconds(1)),
                clock.instant().minus(Duration.ofSeconds(2)), clock.instant());

        deliverJob(JobKind.CHARGE, order, 1);

        awaitFailed(order, Reason.BANK_UNAVAILABLE);
        assertEventsStayAt(order, 1);
        assertThat(bank.allChargeRequests()).isZero();
    }

    @Test
    void theSameRetryJobDeliveredTwiceChargesOnce() {
        UUID order = UUID.randomUUID();
        insertPayment(order, "CHARGE_DEFERRED", clock.instant().plus(Duration.ofMinutes(10)), clock.instant(), clock.instant());

        deliverJob(JobKind.CHARGE, order, 1);
        deliverJob(JobKind.CHARGE, order, 1);

        awaitEvent(order, PaymentSucceeded.class);
        assertEventsStayAt(order, 1);
        assertThat(bank.chargeRequests(order)).isEqualTo(1);
    }

    @Test
    void aRetryThatGetsNoAnswerGoesToTheRecheckLikeAFirstTry() {
        bank.behave(Behaviour.HANGS_AFTER_RECORDING);
        UUID order = UUID.randomUUID();
        insertPayment(order, "CHARGE_DEFERRED", clock.instant().plus(Duration.ofMinutes(10)), clock.instant(), clock.instant());

        deliverJob(JobKind.CHARGE, order, 1);

        awaitEvent(order, PaymentUnknown.class);
        bank.behave(Behaviour.NORMAL);
        awaitEvent(order, PaymentSucceeded.class);
        assertThat(eventsFor(order)).noneMatch(PaymentFailed.class::isInstance);
        assertThat(bank.statusOf(order)).contains("CHARGED");
    }

    @Test
    void aRetryThatIsDeclinedEndsAsDeclined() {
        UUID order = UUID.randomUUID();
        insertPayment(order, "CHARGE_DEFERRED", clock.instant().plus(Duration.ofMinutes(10)), clock.instant(), clock.instant());
        bank.preload(order, "DECLINED", AMOUNT);

        deliverJob(JobKind.CHARGE, order, 1);

        awaitFailed(order, Reason.DECLINED);
        assertThat(bank.chargeRequests(order)).isEqualTo(1);
    }
}
