package io.github.felixsimbolon.rebut.payment.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.ChargePayment;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.PayoutSeller;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.RefundPayment;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentRefunded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PayoutCompleted;
import io.github.felixsimbolon.rebut.contracts.payment.Purpose;
import io.github.felixsimbolon.rebut.payment.StubBank;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Paying the seller of a resold ticket, and a resale payment's purpose carried through to its events. */
class PayoutTests extends PaymentTestBase {

    @Autowired
    SafetyNet safetyNet;

    @Test
    void aResaleChargeAndRefundReportTheirPurpose() {
        UUID purchase = UUID.randomUUID();

        send(new ChargePayment(UUID.randomUUID(), purchase, AMOUNT, TOKEN_OK,
                clock.instant().plus(Duration.ofMinutes(10)), Purpose.RESALE));

        assertThat(awaitEvent(purchase, PaymentSucceeded.class).purpose()).isEqualTo(Purpose.RESALE);
        send(new RefundPayment(UUID.randomUUID(), purchase, Purpose.RESALE));
        assertThat(awaitEvent(purchase, PaymentRefunded.class).purpose()).isEqualTo(Purpose.RESALE);
    }

    @Test
    void theSellerIsPaidOnceHoweverOftenTheCommandArrives() {
        UUID purchase = UUID.randomUUID();
        PayoutSeller command = new PayoutSeller(UUID.randomUUID(), purchase, AMOUNT, "user-seller");

        send(command);
        send(command);
        send(new PayoutSeller(UUID.randomUUID(), purchase, AMOUNT, "user-seller"));

        awaitEvent(purchase, PayoutCompleted.class);
        assertEventsStayAt(purchase, 1);
        assertThat(bank.payout(purchase)).contains(new StubBank.Payout(AMOUNT, "user-seller"));
        assertThat(bank.payoutsMade(purchase)).isEqualTo(1);
    }

    @Test
    void aPayoutTheBankRefusesIsRetriedUntilItGoesThrough() {
        UUID purchase = UUID.randomUUID();
        bank.payoutsDown(true);

        send(new PayoutSeller(UUID.randomUUID(), purchase, AMOUNT, "user-seller"));
        await().atMost(Duration.ofSeconds(30)).until(() -> payoutStatus(purchase).equals("PENDING"));
        circuitBreaker.reset();
        bank.payoutsDown(false);

        awaitEvent(purchase, PayoutCompleted.class);
        assertThat(payoutStatus(purchase)).isEqualTo("PAID");
        assertThat(bank.payoutsMade(purchase)).isEqualTo(1);
    }

    @Test
    void aPayoutWhoseAnswerWasLostIsNotPaidAgain() {
        UUID purchase = UUID.randomUUID();
        bank.losePayoutReply(true);

        send(new PayoutSeller(UUID.randomUUID(), purchase, AMOUNT, "user-seller"));

        awaitEvent(purchase, PayoutCompleted.class);
        assertThat(bank.payoutsMade(purchase)).isEqualTo(1);
    }

    @Test
    void theSafetyNetPicksUpAPayoutWhoseJobWentMissing() {
        UUID purchase = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO payouts (reference_id, payee, amount, status, next_attempt_at, created_at, updated_at)
                        VALUES (:id, 'user-seller', :amount, 'PENDING', :due, :due, :due)
                        """)
                .param("id", purchase)
                .param("amount", AMOUNT)
                .param("due", utc(clock.instant()))
                .update();
        clock.advance(Duration.ofMinutes(2));

        safetyNet.run();

        awaitEvent(purchase, PayoutCompleted.class);
        assertThat(bank.payoutsMade(purchase)).isEqualTo(1);
    }

    private String payoutStatus(UUID purchase) {
        return jdbc.sql("SELECT status FROM payouts WHERE reference_id = :id").param("id", purchase)
                .query(String.class).optional().orElse("");
    }
}
