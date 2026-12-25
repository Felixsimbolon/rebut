package io.github.felixsimbolon.rebut.payment.payment;

import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed.Reason;
import io.github.felixsimbolon.rebut.payment.PaymentProperties;
import io.github.felixsimbolon.rebut.payment.jobs.JobKind;
import io.github.felixsimbolon.rebut.payment.jobs.JobQueues;
import io.github.felixsimbolon.rebut.payment.payment.Payments.LostJob;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Picks up what a crash left behind. A payment is committed before the work that follows it, so a crash in
 * between leaves a row with nobody on it. The database is the source of truth; the RabbitMQ jobs are only
 * reminders, and this re-sends the ones that went missing. Several instances can run it at once.
 */
@Service
public class SafetyNet {

    private static final Logger log = LoggerFactory.getLogger(SafetyNet.class);

    /** A re-published job goes to the longest wait: it is late already, and the bank may be struggling. */
    private static final int RESCUE_ATTEMPT = 3;

    private final TransactionTemplate tx;
    private final Payments payments;
    private final Payouts payouts;
    private final Outcomes outcomes;
    private final JobQueues jobs;
    private final Clock clock;
    private final PaymentProperties.SafetyNet settings;

    SafetyNet(TransactionTemplate tx, Payments payments, Payouts payouts, Outcomes outcomes, JobQueues jobs,
            Clock clock, PaymentProperties properties) {
        this.tx = tx;
        this.payments = payments;
        this.payouts = payouts;
        this.outcomes = outcomes;
        this.jobs = jobs;
        this.clock = clock;
        this.settings = properties.safetyNet();
    }

    public void run() {
        recoverStuckCharges();
        republishLostJobs();
        republishLostPayouts();
    }

    /**
     * A payment stuck in CHARGING may or may not have reached the bank. UNKNOWN sends the question to the re-check.
     * CHARGE_DEFERRED is not taken here: it is known that nothing was sent, and its retry job is rescued below.
     */
    void recoverStuckCharges() {
        Instant cutoff = clock.instant().minus(settings.chargingStuckAfter());
        List<UUID> recovered = tx.execute(status -> {
            List<UUID> stuck = payments.lockStuckCharging(cutoff, settings.batchSize());
            return stuck.stream().filter(outcomes::unknown).toList();
        });
        for (UUID orderId : recovered) {
            log.warn("Payment of order {} was stuck in CHARGING, now UNKNOWN", orderId);
            jobs.schedule(JobKind.RECHECK, orderId, 1);
        }
    }

    void republishLostJobs() {
        Instant now = clock.instant();
        Instant cutoff = now.minus(settings.jobLostAfter());
        List<LostJob> lost = tx.execute(status -> {
            List<LostJob> resend = new ArrayList<>();
            for (LostJob job : payments.lockLostJobs(cutoff, settings.batchSize())) {
                // Past the deadline a deferred charge may not start, so it fails here without waiting for RabbitMQ.
                if (job.status() == PaymentStatus.CHARGE_DEFERRED && !now.isBefore(job.holdExpiresAt())) {
                    outcomes.failed(job.orderId(), PaymentStatus.CHARGE_DEFERRED, Reason.BANK_UNAVAILABLE);
                    continue;
                }
                payments.setNextAttempt(job.orderId(), job.status(), now.plus(jobs.delay(kind(job), RESCUE_ATTEMPT)));
                resend.add(job);
            }
            return resend;
        });
        for (LostJob job : lost) {
            log.warn("The job for order {} ({}) never ran, scheduling it again", job.orderId(), job.status());
            jobs.schedule(kind(job), job.orderId(), RESCUE_ATTEMPT);
        }
    }

    /** A payout whose first call or retry never happened, because the service stopped in between. */
    void republishLostPayouts() {
        Instant now = clock.instant();
        Instant cutoff = now.minus(settings.jobLostAfter());
        List<UUID> lost = tx.execute(status -> {
            List<UUID> due = payouts.lockLostJobs(cutoff, settings.batchSize());
            due.forEach(id -> payouts.setNextAttempt(id, now.plus(jobs.delay(JobKind.PAYOUT, RESCUE_ATTEMPT))));
            return due;
        });
        for (UUID purchaseId : lost) {
            log.warn("The payout job of resale {} never ran, scheduling it again", purchaseId);
            jobs.schedule(JobKind.PAYOUT, purchaseId, RESCUE_ATTEMPT);
        }
    }

    private static JobKind kind(LostJob job) {
        return switch (job.status()) {
            case CHARGE_DEFERRED -> JobKind.CHARGE;
            case UNKNOWN -> JobKind.RECHECK;
            case REFUND_PENDING -> JobKind.REFUND;
            default -> throw new IllegalStateException("No job for a payment in " + job.status());
        };
    }
}
