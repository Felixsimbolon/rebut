package io.github.felixsimbolon.rebut.payment.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentRefunded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RefundTests extends PaymentTestBase {

    private UUID paidOrder() {
        UUID order = UUID.randomUUID();
        send(charge(order, TOKEN_OK));
        awaitEvent(order, PaymentSucceeded.class);
        return order;
    }

    @Test
    void refundAsksTheBankAndReportsPaymentRefunded() {
        UUID order = paidOrder();

        send(refundCommand(order));

        awaitEvent(order, PaymentRefunded.class);
        assertThat(statusOf(order)).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(bank.statusOf(order)).contains("REFUNDED");
    }

    @Test
    void aRefundTheBankCannotDoYetIsRetriedThroughRabbitMqUntilItWorks() {
        UUID order = paidOrder();
        bank.refundsDown(true);

        send(refundCommand(order));

        awaitStatus(order, PaymentStatus.REFUND_PENDING);
        await().atMost(Duration.ofSeconds(10)).until(() -> bank.refundRequests(order) >= 6);
        assertThat(eventsFor(order)).noneMatch(PaymentRefunded.class::isInstance);
        bank.refundsDown(false);

        awaitEvent(order, PaymentRefunded.class);
        assertThat(statusOf(order)).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(bank.statusOf(order)).contains("REFUNDED");
    }

    @Test
    void askingForTheSameRefundTwiceRefundsOnce() {
        UUID order = paidOrder();

        send(refundCommand(order));
        send(refundCommand(order));

        awaitEvent(order, PaymentRefunded.class);
        assertEventsStayAt(order, 2);
        assertThat(bank.refundRequests(order)).isEqualTo(1);
    }

    @Test
    void aRefundWhileTheFirstOneIsStillBeingRetriedStartsNothingNew() {
        UUID order = paidOrder();
        bank.refundsDown(true);
        send(refundCommand(order));
        awaitStatus(order, PaymentStatus.REFUND_PENDING);

        send(refundCommand(order));
        send(refundCommand(order));
        bank.refundsDown(false);

        awaitEvent(order, PaymentRefunded.class);
        assertEventsStayAt(order, 2);
    }

    @Test
    void aRefundForAPaymentThatNeverSucceededChangesNothing() {
        UUID order = UUID.randomUUID();
        send(charge(order, "tok_decline"));
        awaitStatus(order, PaymentStatus.FAILED);

        send(refundCommand(order));

        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(statusOf(order)).isEqualTo(PaymentStatus.FAILED);
            assertThat(bank.refundRequests(order)).isZero();
        });
    }

    @Test
    void aRefundThatNeverGetsAnAnswerGivesUpOntoTheDeadLetterQueueAndStaysPending() {
        UUID order = paidOrder();
        bank.refundsDown(true);
        send(refundCommand(order));
        awaitStatus(order, PaymentStatus.REFUND_PENDING);
        await().atMost(Duration.ofSeconds(10)).until(() -> bank.refundRequests(order) >= 6);

        clock.advance(Duration.ofHours(2));

        await().atMost(Duration.ofSeconds(15)).until(() -> queued("payment.refund.dlq") == 1);
        assertThat(statusOf(order)).isEqualTo(PaymentStatus.REFUND_PENDING);
    }
}
