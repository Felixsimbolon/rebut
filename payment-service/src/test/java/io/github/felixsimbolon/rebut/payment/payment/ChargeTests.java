package io.github.felixsimbolon.rebut.payment.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.ChargePayment;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed.Reason;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentUnknown;
import io.github.felixsimbolon.rebut.payment.StubBank.Behaviour;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChargeTests extends PaymentTestBase {

    @Test
    void approvedChargeIsReportedAsSucceededAndChargedOnce() {
        UUID order = UUID.randomUUID();

        send(charge(order, "tok_ok"));

        awaitEvent(order, PaymentSucceeded.class);
        assertThat(statusOf(order)).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(bank.statusOf(order)).contains("CHARGED");
        assertThat(bank.chargeRequests(order)).isEqualTo(1);
    }

    @Test
    void declinedChargeIsReportedAsFailedWithNoMoneyMoved() {
        UUID order = UUID.randomUUID();

        send(charge(order, "tok_decline"));

        awaitFailed(order, Reason.DECLINED);
        assertThat(statusOf(order)).isEqualTo(PaymentStatus.FAILED);
        assertThat(bank.statusOf(order)).contains("DECLINED");
    }

    @Test
    void chargeAfterTheHoldDeadlineIsRefusedAndTheBankIsNeverCalled() {
        UUID order = UUID.randomUUID();
        ChargePayment late = new ChargePayment(UUID.randomUUID(), order, AMOUNT, "tok_ok", clock.instant());

        send(late);

        awaitFailed(order, Reason.TOO_LATE);
        assertThat(statusOf(order)).isEqualTo(PaymentStatus.FAILED);
        assertEventsStayAt(order, 1);
        assertThat(bank.allChargeRequests()).isZero();
    }

    @Test
    void theSameCommandDeliveredTwiceIsChargedOnce() {
        UUID order = UUID.randomUUID();
        ChargePayment command = charge(order, "tok_ok");

        send(command);
        send(command);

        awaitEvent(order, PaymentSucceeded.class);
        assertEventsStayAt(order, 1);
        assertThat(bank.chargeRequests(order)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM inbox").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void aSecondCommandForTheSameOrderWithANewMessageIdDoesNotChargeAgain() {
        UUID order = UUID.randomUUID();

        send(charge(order, "tok_ok"));
        send(charge(order, "tok_ok"));

        awaitEvent(order, PaymentSucceeded.class);
        assertEventsStayAt(order, 1);
        assertThat(bank.chargeRequests(order)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM payments").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void aSilentBankLeavesThePaymentUnknownAfterTheRetries() {
        bank.behave(Behaviour.HANGS_AFTER_RECORDING);
        UUID order = UUID.randomUUID();

        send(charge(order, "tok_ok"));

        awaitEvent(order, PaymentUnknown.class);
        assertThat(bank.chargeRequests(order)).isEqualTo(3);
    }

    @Test
    void aRetryAfterOneLostReplyFindsTheChargeAndSucceeds() {
        UUID order = UUID.randomUUID();

        send(charge(order, "tok_no_reply"));

        awaitEvent(order, PaymentSucceeded.class);
        assertThat(bank.chargeRequests(order)).isEqualTo(2);
        assertThat(eventsFor(order)).noneMatch(PaymentUnknown.class::isInstance);
    }

    @Test
    void whenTheBankIsDownLongEnoughTheCircuitOpensAndLaterChargesFailFastWithoutCallingIt() {
        bank.behave(Behaviour.DOWN);
        // The failing calls of earlier charges and of their re-checks all count, so the circuit opens part way
        // through some charge. A charge that had already sent a call must end UNKNOWN, since the bank may have
        // taken the money; only one that sent nothing may fail with BANK_UNAVAILABLE.
        for (int i = 0; i < 10 && circuitBreaker.getState() != CircuitBreaker.State.OPEN; i++) {
            UUID order = UUID.randomUUID();
            send(charge(order, TOKEN_OK));
            PaymentEvent outcome = awaitEvent(order, PaymentEvent.class);
            if (outcome instanceof PaymentFailed) {
                assertThat(bank.chargeRequests(order)).isZero();
            } else {
                assertThat(outcome).isInstanceOf(PaymentUnknown.class);
                assertThat(bank.chargeRequests(order)).isPositive();
            }
        }
        await().atMost(Duration.ofSeconds(5)).until(() -> circuitBreaker.getState() == CircuitBreaker.State.OPEN);
        int callsSoFar = bank.allChargeRequests();

        UUID order = UUID.randomUUID();
        send(charge(order, TOKEN_OK));

        awaitFailed(order, Reason.BANK_UNAVAILABLE);
        assertThat(statusOf(order)).isEqualTo(PaymentStatus.FAILED);
        assertThat(bank.allChargeRequests()).isEqualTo(callsSoFar);
    }
}
