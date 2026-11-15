package io.github.felixsimbolon.rebut.payment.payment;

import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed.Reason;
import io.github.felixsimbolon.rebut.payment.bank.BankClient;
import io.github.felixsimbolon.rebut.payment.bank.BankClient.LookupResult;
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
 * Settles a charge the bank never answered, by asking the bank what happened to it. It keeps asking
 * after the hold deadline too: a charge found late still has to be reported, so Order can refund it.
 */
@Service
public class RecheckService {

    private static final Logger log = LoggerFactory.getLogger(RecheckService.class);

    private final TransactionTemplate tx;
    private final Payments payments;
    private final Outcomes outcomes;
    private final BankClient bank;
    private final JobQueues jobs;
    private final Clock clock;

    RecheckService(TransactionTemplate tx, Payments payments, Outcomes outcomes, BankClient bank, JobQueues jobs,
            Clock clock) {
        this.tx = tx;
        this.payments = payments;
        this.outcomes = outcomes;
        this.bank = bank;
        this.jobs = jobs;
        this.clock = clock;
    }

    public JobResult check(UUID orderId, int attempt) {
        Payment payment = payments.find(orderId).filter(p -> p.status() == PaymentStatus.UNKNOWN).orElse(null);
        if (payment == null) {
            return JobResult.DONE;
        }

        LookupResult answer = bank.lookup(orderId);

        switch (answer) {
            case CHARGED -> tx.executeWithoutResult(s -> outcomes.succeeded(orderId, PaymentStatus.UNKNOWN));
            case DECLINED -> tx.executeWithoutResult(s -> outcomes.failed(orderId, PaymentStatus.UNKNOWN, Reason.DECLINED));
            case NEVER_RECEIVED ->
                    tx.executeWithoutResult(s -> outcomes.failed(orderId, PaymentStatus.UNKNOWN, Reason.BANK_UNAVAILABLE));
            case PROCESSING, NO_ANSWER -> {
                return askAgainLater(payment, attempt);
            }
        }
        return JobResult.DONE;
    }

    private JobResult askAgainLater(Payment payment, int attempt) {
        UUID orderId = payment.orderId();
        Instant now = clock.instant();
        Instant since = payment.firstUnknownAt() != null ? payment.firstUnknownAt() : payment.updatedAt();
        if (now.isAfter(since.plus(jobs.giveUpAfter(JobKind.RECHECK)))) {
            // Cleared so the safety net leaves it alone: from here on a person has to look at it.
            tx.executeWithoutResult(s -> payments.setNextAttempt(orderId, PaymentStatus.UNKNOWN, null));
            log.error("Gave up asking the bank about order {} since {}; the payment stays UNKNOWN", orderId, since);
            return JobResult.GAVE_UP;
        }
        int next = attempt + 1;
        Instant due = now.plus(jobs.delay(JobKind.RECHECK, next));
        boolean stillUnknown = Boolean.TRUE.equals(tx.execute(s -> payments.setNextAttempt(orderId, PaymentStatus.UNKNOWN, due)));
        if (stillUnknown) {
            jobs.schedule(JobKind.RECHECK, orderId, next);
        }
        return JobResult.DONE;
    }
}
