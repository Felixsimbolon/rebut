package io.github.felixsimbolon.rebut.payment.payment;

import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.RefundPayment;
import io.github.felixsimbolon.rebut.messaging.Inbox;
import io.github.felixsimbolon.rebut.payment.bank.BankClient;
import io.github.felixsimbolon.rebut.payment.bank.BankClient.RefundResult;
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
 * Gives the money back for a payment that succeeded but whose order cannot be fulfilled. Like charging,
 * the bank call sits between two short transactions. If the bank does not confirm, a job keeps trying.
 */
@Service
public class RefundService {

    private static final Logger log = LoggerFactory.getLogger(RefundService.class);

    private final TransactionTemplate tx;
    private final Inbox inbox;
    private final Payments payments;
    private final Outcomes outcomes;
    private final BankClient bank;
    private final JobQueues jobs;
    private final Clock clock;

    RefundService(TransactionTemplate tx, Inbox inbox, Payments payments, Outcomes outcomes, BankClient bank,
            JobQueues jobs, Clock clock) {
        this.tx = tx;
        this.inbox = inbox;
        this.payments = payments;
        this.outcomes = outcomes;
        this.bank = bank;
        this.jobs = jobs;
        this.clock = clock;
    }

    public void refund(RefundPayment command) {
        UUID orderId = command.orderId();
        boolean started = Boolean.TRUE.equals(tx.execute(status -> begin(command)));
        if (!started) {
            return;
        }

        if (bank.refund(orderId) == RefundResult.REFUNDED) {
            tx.executeWithoutResult(status -> outcomes.refunded(orderId));
        } else {
            jobs.schedule(JobKind.REFUND, orderId, 1);
        }
    }

    private boolean begin(RefundPayment command) {
        if (!inbox.firstTime(command.messageId())) {
            return false;
        }
        UUID orderId = command.orderId();
        Instant now = clock.instant();
        if (payments.startRefund(orderId, now, now.plus(jobs.delay(JobKind.REFUND, 1)))) {
            return true;
        }
        PaymentStatus status = payments.find(orderId).map(Payment::status).orElse(null);
        switch (status) {
            // The job for the refund is already running or has finished.
            case REFUND_PENDING, REFUNDED -> log.info("Refund of order {} is already {}", orderId, status);
            case null, default -> log.warn("Refund asked for order {} whose payment is {}; Order should only ask after PaymentSucceeded",
                    orderId, status == null ? "missing" : status);
        }
        return false;
    }

    public JobResult retry(UUID orderId, int attempt) {
        Payment payment = payments.find(orderId).filter(p -> p.status() == PaymentStatus.REFUND_PENDING).orElse(null);
        if (payment == null) {
            return JobResult.DONE;
        }

        if (bank.refund(orderId) == RefundResult.REFUNDED) {
            tx.executeWithoutResult(status -> outcomes.refunded(orderId));
            return JobResult.DONE;
        }

        Instant now = clock.instant();
        Instant since = payment.refundStartedAt() != null ? payment.refundStartedAt() : payment.updatedAt();
        if (now.isAfter(since.plus(jobs.giveUpAfter(JobKind.REFUND)))) {
            tx.executeWithoutResult(s -> payments.setNextAttempt(orderId, PaymentStatus.REFUND_PENDING, null));
            log.error("Gave up refunding order {} since {}; the payment stays REFUND_PENDING", orderId, since);
            return JobResult.GAVE_UP;
        }
        int next = attempt + 1;
        Instant due = now.plus(jobs.delay(JobKind.REFUND, next));
        boolean stillPending = Boolean.TRUE.equals(
                tx.execute(s -> payments.setNextAttempt(orderId, PaymentStatus.REFUND_PENDING, due)));
        if (stillPending) {
            jobs.schedule(JobKind.REFUND, orderId, next);
        }
        return JobResult.DONE;
    }
}
