package io.github.felixsimbolon.rebut.payment.payment;

import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.PayoutSeller;
import io.github.felixsimbolon.rebut.messaging.Inbox;
import io.github.felixsimbolon.rebut.payment.bank.BankClient;
import io.github.felixsimbolon.rebut.payment.bank.BankClient.PayoutResult;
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
 * Pays the seller of a resold ticket, once. The row is saved before the bank is called, the resale purchase id is
 * the bank's idempotency key, and a retry asks the bank what it already did before sending the money again.
 */
@Service
public class PayoutService {

    private static final Logger log = LoggerFactory.getLogger(PayoutService.class);

    private final TransactionTemplate tx;
    private final Inbox inbox;
    private final Payouts payouts;
    private final Outcomes outcomes;
    private final BankClient bank;
    private final JobQueues jobs;
    private final Clock clock;

    PayoutService(TransactionTemplate tx, Inbox inbox, Payouts payouts, Outcomes outcomes, BankClient bank,
            JobQueues jobs, Clock clock) {
        this.tx = tx;
        this.inbox = inbox;
        this.payouts = payouts;
        this.outcomes = outcomes;
        this.bank = bank;
        this.jobs = jobs;
        this.clock = clock;
    }

    public void pay(PayoutSeller command) {
        UUID purchaseId = command.orderId();
        if (!Boolean.TRUE.equals(tx.execute(status -> begin(command)))) {
            return;
        }
        if (bank.payout(purchaseId, command.amount(), command.payee()) == PayoutResult.PAID) {
            tx.executeWithoutResult(status -> outcomes.paidOut(purchaseId));
        } else {
            jobs.schedule(JobKind.PAYOUT, purchaseId, 1);
        }
    }

    private boolean begin(PayoutSeller command) {
        if (!inbox.firstTime(command.messageId())) {
            return false;
        }
        Instant now = clock.instant();
        boolean created = payouts.create(command.orderId(), command.payee(), command.amount(), now,
                now.plus(jobs.delay(JobKind.PAYOUT, 1)));
        if (!created) {
            log.info("Resale {} already has a payout, ignoring the repeated command", command.orderId());
        }
        return created;
    }

    public JobResult retry(UUID purchaseId, int attempt) {
        Payouts.Payout payout = payouts.find(purchaseId).filter(p -> Payouts.PENDING.equals(p.status())).orElse(null);
        if (payout == null) {
            return JobResult.DONE;
        }
        // Asked first: an earlier call may have paid although its answer was lost.
        boolean paid = switch (bank.lookupPayout(purchaseId)) {
            case PAID -> true;
            case NOT_FOUND -> bank.payout(purchaseId, payout.amount(), payout.payee()) == PayoutResult.PAID;
            case NO_ANSWER -> false;
        };
        if (paid) {
            tx.executeWithoutResult(status -> outcomes.paidOut(purchaseId));
            return JobResult.DONE;
        }

        Instant now = clock.instant();
        if (now.isAfter(payout.createdAt().plus(jobs.giveUpAfter(JobKind.PAYOUT)))) {
            tx.executeWithoutResult(s -> payouts.setNextAttempt(purchaseId, null));
            log.error("Gave up paying the seller of resale {} since {}; the payout stays PENDING", purchaseId,
                    payout.createdAt());
            return JobResult.GAVE_UP;
        }
        int next = attempt + 1;
        Instant due = now.plus(jobs.delay(JobKind.PAYOUT, next));
        if (Boolean.TRUE.equals(tx.execute(s -> payouts.setNextAttempt(purchaseId, due)))) {
            jobs.schedule(JobKind.PAYOUT, purchaseId, next);
        }
        return JobResult.DONE;
    }
}
