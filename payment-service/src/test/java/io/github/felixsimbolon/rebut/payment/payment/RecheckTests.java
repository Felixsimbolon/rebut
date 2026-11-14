package io.github.felixsimbolon.rebut.payment.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed.Reason;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentUnknown;
import io.github.felixsimbolon.rebut.payment.StubBank.Behaviour;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RecheckTests extends PaymentTestBase {

    @Test
    void anUnknownChargeThatTheBankDidTakeEndsAsSucceeded() {
        bank.behave(Behaviour.HANGS_AFTER_RECORDING);
        UUID order = UUID.randomUUID();
        send(charge(order, TOKEN_OK));
        awaitEvent(order, PaymentUnknown.class);
        bank.behave(Behaviour.NORMAL);

        awaitEvent(order, PaymentSucceeded.class);

        assertThat(statusOf(order)).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(eventsFor(order)).noneMatch(PaymentFailed.class::isInstance);
        assertThat(payments.find(order).orElseThrow().nextAttemptAt()).isNull();
    }

    @Test
    void aSlowChargeStillProcessingIsAskedAboutAgainAndNeverReportedAsFailed() {
        bank.slowDelay(Duration.ofMillis(2500));
        UUID order = UUID.randomUUID();

        send(charge(order, "tok_slow"));

        awaitEvent(order, PaymentUnknown.class);
        awaitEvent(order, PaymentSucceeded.class);
        assertThat(bank.lookupRequests(order)).isGreaterThanOrEqualTo(2);
        assertThat(eventsFor(order)).noneMatch(PaymentFailed.class::isInstance);
        assertThat(bank.statusOf(order)).contains("CHARGED");
    }

    @Test
    void aChargeTheBankNeverReceivedEndsAsBankUnavailable() {
        bank.behave(Behaviour.HANGS_WITHOUT_RECORDING);
        UUID order = UUID.randomUUID();
        send(charge(order, TOKEN_OK));
        awaitEvent(order, PaymentUnknown.class);
        bank.behave(Behaviour.NORMAL);

        awaitFailed(order, Reason.BANK_UNAVAILABLE);

        assertThat(statusOf(order)).isEqualTo(PaymentStatus.FAILED);
        assertThat(bank.statusOf(order)).isEmpty();
    }

    @Test
    void aDeclinedChargeFoundByTheRecheckEndsAsDeclined() {
        UUID order = UUID.randomUUID();
        bank.behave(Behaviour.HANGS_WITHOUT_RECORDING);
        send(charge(order, "tok_decline"));
        awaitEvent(order, PaymentUnknown.class);
        bank.preload(order, "DECLINED", AMOUNT);
        bank.behave(Behaviour.NORMAL);

        awaitFailed(order, Reason.DECLINED);
    }

    @Test
    void aChargeFoundAfterTheHoldDeadlineIsStillReportedSoOrderCanRefundIt() {
        bank.behave(Behaviour.HANGS_AFTER_RECORDING);
        UUID order = UUID.randomUUID();
        send(charge(order, TOKEN_OK));
        awaitEvent(order, PaymentUnknown.class);
        clock.advance(Duration.ofMinutes(30));
        bank.behave(Behaviour.NORMAL);

        awaitEvent(order, PaymentSucceeded.class);
    }

    @Test
    void aRecheckThatNeverGetsAnAnswerGivesUpOntoTheDeadLetterQueueAndLeavesThePaymentUnknown() {
        bank.behave(Behaviour.HANGS_AFTER_RECORDING);
        bank.lookupsDown(true);
        UUID order = UUID.randomUUID();
        send(charge(order, TOKEN_OK));
        awaitEvent(order, PaymentUnknown.class);
        await().atMost(Duration.ofSeconds(10)).until(() -> bank.lookupRequests(order) >= 2);

        clock.advance(Duration.ofHours(1).plusMinutes(1));

        await().atMost(Duration.ofSeconds(15)).until(() -> queued("payment.recheck.dlq") == 1);
        assertThat(statusOf(order)).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(payments.find(order).orElseThrow().nextAttemptAt()).isNull();
        assertThat(eventsFor(order)).noneMatch(PaymentFailed.class::isInstance);
    }
}
