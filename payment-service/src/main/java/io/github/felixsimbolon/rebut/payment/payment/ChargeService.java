package io.github.felixsimbolon.rebut.payment.payment;

import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.ChargePayment;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed.Reason;
import io.github.felixsimbolon.rebut.messaging.Inbox;
import io.github.felixsimbolon.rebut.payment.bank.BankClient;
import io.github.felixsimbolon.rebut.payment.bank.BankClient.ChargeResult;
import io.github.felixsimbolon.rebut.payment.jobs.JobKind;
import io.github.felixsimbolon.rebut.payment.jobs.JobQueues;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Charging is three steps: record that we are about to charge, call the bank, record what it said.
 * The bank call sits between two short transactions so no database transaction waits on the network.
 * A crash between the steps leaves the payment in CHARGING, which the safety net picks up.
 */
@Service
public class ChargeService {

    private static final Logger log = LoggerFactory.getLogger(ChargeService.class);

    private record Charge(UUID orderId, long amount, String paymentMethod) {
    }

    private final TransactionTemplate tx;
    private final Inbox inbox;
    private final Payments payments;
    private final Outcomes outcomes;
    private final BankClient bank;
    private final JobQueues jobs;
    private final Clock clock;

    ChargeService(TransactionTemplate tx, Inbox inbox, Payments payments, Outcomes outcomes, BankClient bank,
            JobQueues jobs, Clock clock) {
        this.tx = tx;
        this.inbox = inbox;
        this.payments = payments;
        this.outcomes = outcomes;
        this.bank = bank;
        this.jobs = jobs;
        this.clock = clock;
    }

    public void charge(ChargePayment command) {
        Charge charge = tx.execute(status -> begin(command));
        if (charge == null) {
            return;
        }

        ChargeResult result = bank.charge(charge.orderId(), charge.amount(), charge.paymentMethod());

        boolean scheduleRecheck = Boolean.TRUE.equals(tx.execute(status -> record(charge.orderId(), result)));
        if (scheduleRecheck) {
            jobs.schedule(JobKind.RECHECK, charge.orderId(), 1);
        }
    }

    /** Returns what to charge, or null if there is nothing to do: a repeat, or a charge that is too late. */
    private Charge begin(ChargePayment command) {
        if (!inbox.firstTime(command.messageId())) {
            return null;
        }
        Instant now = clock.instant();
        boolean tooLate = !now.isBefore(command.holdExpiresAt());
        PaymentStatus status = tooLate ? PaymentStatus.FAILED : PaymentStatus.CHARGING;
        String failureReason = tooLate ? Reason.TOO_LATE.name() : null;
        // A second command for the same order, even with a new message id, must not charge again.
        if (!payments.create(command.orderId(), command.amount(), command.paymentMethod(), command.holdExpiresAt(),
                status, failureReason, now)) {
            log.info("Order {} already has a payment, ignoring the repeated charge command", command.orderId());
            return null;
        }
        if (tooLate) {
            outcomes.tooLate(command.orderId());
            return null;
        }
        return new Charge(command.orderId(), command.amount(), command.paymentMethod());
    }

    /** Returns true when the payment went to UNKNOWN and a re-check must be scheduled. */
    private boolean record(UUID orderId, ChargeResult result) {
        switch (result) {
            case CHARGED -> outcomes.succeeded(orderId, PaymentStatus.CHARGING);
            case DECLINED -> outcomes.failed(orderId, PaymentStatus.CHARGING, Reason.DECLINED);
            case CIRCUIT_OPEN -> outcomes.failed(orderId, PaymentStatus.CHARGING, Reason.BANK_UNAVAILABLE);
            case UNKNOWN -> {
                return outcomes.unknown(orderId);
            }
        }
        return false;
    }
}
