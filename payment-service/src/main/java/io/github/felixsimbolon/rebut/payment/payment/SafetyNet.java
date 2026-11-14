package io.github.felixsimbolon.rebut.payment.payment;

import io.github.felixsimbolon.rebut.payment.PaymentProperties;
import io.github.felixsimbolon.rebut.payment.jobs.JobKind;
import io.github.felixsimbolon.rebut.payment.jobs.JobQueues;
import io.github.felixsimbolon.rebut.payment.payment.Payments.LostJob;
import java.time.Clock;
import java.time.Instant;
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
    private final Outcomes outcomes;
    private final JobQueues jobs;
    private final Clock clock;
    private final PaymentProperties.SafetyNet settings;

    SafetyNet(TransactionTemplate tx, Payments payments, Outcomes outcomes, JobQueues jobs, Clock clock,
            PaymentProperties properties) {
        this.tx = tx;
        this.payments = payments;
        this.outcomes = outcomes;
        this.jobs = jobs;
        this.clock = clock;
        this.settings = properties.safetyNet();
    }

    public void run() {
        recoverStuckCharges();
        republishLostJobs();
    }

    /** A payment stuck in CHARGING may or may not have reached the bank. UNKNOWN sends the question to the re-check. */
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
            List<LostJob> overdue = payments.lockLostJobs(cutoff, settings.batchSize());
            for (LostJob job : overdue) {
                payments.setNextAttempt(job.orderId(), job.status(), now.plus(jobs.delay(kind(job), RESCUE_ATTEMPT)));
            }
            return overdue;
        });
        for (LostJob job : lost) {
            log.warn("The job for order {} ({}) never ran, scheduling it again", job.orderId(), job.status());
            jobs.schedule(kind(job), job.orderId(), RESCUE_ATTEMPT);
        }
    }

    private static JobKind kind(LostJob job) {
        return job.status() == PaymentStatus.UNKNOWN ? JobKind.RECHECK : JobKind.REFUND;
    }
}
