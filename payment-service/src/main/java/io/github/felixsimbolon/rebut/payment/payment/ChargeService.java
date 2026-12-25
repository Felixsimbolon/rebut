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
 * A charge the circuit breaker refused sent nothing, so it waits in CHARGE_DEFERRED and a job runs the
 * same three steps again, with the same idempotency key, until the hold deadline.
 */
@Service
public class ChargeService {

    private static final Logger log = LoggerFactory.getLogger(ChargeService.class);

    private record Charge(UUID orderId, long amount, String paymentMethod, Instant holdExpiresAt) {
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
        if (charge != null) {
            callBank(charge, 1);
        }
    }

    /** Runs the charge-retry job. A repeated or late job finds the payment no longer deferred and does nothing. */
    public JobResult retry(UUID orderId, int attempt) {
        Charge charge = tx.execute(status -> resume(orderId));
        if (charge != null) {
            callBank(charge, attempt + 1);
        }
        return JobResult.DONE;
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
                status, failureReason, command.purpose(), now)) {
            log.info("Order {} already has a payment, ignoring the repeated charge command", command.orderId());
            return null;
        }
        if (tooLate) {
            outcomes.tooLate(command.orderId(), command.purpose());
            return null;
        }
        return new Charge(command.orderId(), command.amount(), command.paymentMethod(), command.holdExpiresAt());
    }

    /** Takes a deferred payment back to CHARGING, or returns null if there is nothing to do. */
    private Charge resume(UUID orderId) {
        Payment payment = payments.find(orderId).filter(p -> p.status() == PaymentStatus.CHARGE_DEFERRED).orElse(null);
        if (payment == null) {
            return null;
        }
        Instant now = clock.instant();
        // No charge starts after the deadline: the hold is gone, and nothing was ever sent.
        if (!now.isBefore(payment.holdExpiresAt())) {
            outcomes.failed(orderId, PaymentStatus.CHARGE_DEFERRED, Reason.BANK_UNAVAILABLE);
            return null;
        }
        if (!payments.resumeCharge(orderId, now)) {
            return null;
        }
        return new Charge(orderId, payment.amount(), payment.paymentMethod(), payment.holdExpiresAt());
    }

    /** {@code retryIfRefused} is the retry attempt to schedule if the circuit breaker refuses this call. */
    private void callBank(Charge charge, int retryIfRefused) {
        ChargeResult result = bank.charge(charge.orderId(), charge.amount(), charge.paymentMethod());

        JobKind next = tx.execute(status -> record(charge, result, retryIfRefused));
        if (next == JobKind.RECHECK) {
            jobs.schedule(JobKind.RECHECK, charge.orderId(), 1);
        } else if (next == JobKind.CHARGE) {
            jobs.schedule(JobKind.CHARGE, charge.orderId(), retryIfRefused);
        }
    }

    /** Returns the job to schedule once this has committed, or null when none is due. */
    private JobKind record(Charge charge, ChargeResult result, int retryIfRefused) {
        UUID orderId = charge.orderId();
        switch (result) {
            case CHARGED -> outcomes.succeeded(orderId, PaymentStatus.CHARGING);
            case DECLINED -> outcomes.failed(orderId, PaymentStatus.CHARGING, Reason.DECLINED);
            case CIRCUIT_OPEN -> {
                return defer(charge, retryIfRefused) ? JobKind.CHARGE : null;
            }
            case UNKNOWN -> {
                return outcomes.unknown(orderId) ? JobKind.RECHECK : null;
            }
        }
        return null;
    }

    /** True when the payment now waits for a retry; false when the retry would come too late and it failed instead. */
    private boolean defer(Charge charge, int attempt) {
        UUID orderId = charge.orderId();
        Instant now = clock.instant();
        Instant due = now.plus(jobs.delay(JobKind.CHARGE, attempt));
        if (!due.isBefore(charge.holdExpiresAt())) {
            outcomes.failed(orderId, PaymentStatus.CHARGING, Reason.BANK_UNAVAILABLE);
            return false;
        }
        if (!payments.deferCharge(orderId, now, due)) {
            return false;
        }
        log.warn("The circuit breaker refused the charge of order {} before sending it; retry {} at {}", orderId, attempt, due);
        return true;
    }
}
