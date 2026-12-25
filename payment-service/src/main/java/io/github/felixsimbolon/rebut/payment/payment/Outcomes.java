package io.github.felixsimbolon.rebut.payment.payment;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentRefunded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentUnknown;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PayoutCompleted;
import io.github.felixsimbolon.rebut.contracts.payment.Purpose;
import io.github.felixsimbolon.rebut.messaging.Outbox;
import io.github.felixsimbolon.rebut.payment.jobs.JobKind;
import io.github.felixsimbolon.rebut.payment.jobs.JobQueues;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The ways a payment changes status, each paired with the event that tells Order. Run inside a transaction:
 * the change and the event are saved together. An event is added only if this call really made the change.
 */
@Component
class Outcomes {

    private final Payments payments;
    private final Payouts payouts;
    private final Outbox outbox;
    private final JobQueues jobs;
    private final Clock clock;
    private final Map<String, Counter> outcomeCounters = new HashMap<>();

    Outcomes(Payments payments, Payouts payouts, Outbox outbox, JobQueues jobs, Clock clock, MeterRegistry metrics) {
        this.payments = payments;
        this.payouts = payouts;
        this.outbox = outbox;
        this.jobs = jobs;
        this.clock = clock;
        for (String outcome : List.of("succeeded", "declined", "bank_unavailable", "too_late", "unknown", "refunded",
                "paid_out")) {
            outcomeCounters.put(outcome, Counter.builder("payment.outcomes")
                    .description("Payments and payouts that reached an outcome, counted once per status change")
                    .tag("outcome", outcome)
                    .register(metrics));
        }
    }

    boolean succeeded(UUID orderId, PaymentStatus from) {
        Optional<Purpose> settled = payments.settle(orderId, from, PaymentStatus.SUCCEEDED, null, clock.instant());
        settled.ifPresent(purpose -> {
            publish(new PaymentSucceeded(UUID.randomUUID(), orderId, purpose));
            count("succeeded");
        });
        return settled.isPresent();
    }

    boolean failed(UUID orderId, PaymentStatus from, PaymentFailed.Reason reason) {
        Optional<Purpose> settled = payments.settle(orderId, from, PaymentStatus.FAILED, reason.name(), clock.instant());
        settled.ifPresent(purpose -> {
            publish(new PaymentFailed(UUID.randomUUID(), orderId, reason, purpose));
            count(reason.name().toLowerCase(Locale.ROOT));
        });
        return settled.isPresent();
    }

    /** The payment row was created already FAILED, so only the event is left to add. */
    void tooLate(UUID orderId, Purpose purpose) {
        publish(new PaymentFailed(UUID.randomUUID(), orderId, PaymentFailed.Reason.TOO_LATE, purpose));
        count("too_late");
    }

    /** Leaves CHARGING for UNKNOWN. The caller schedules the first re-check once this has committed. */
    boolean unknown(UUID orderId) {
        Instant now = clock.instant();
        Optional<Purpose> marked = payments.markUnknown(orderId, now, now.plus(jobs.delay(JobKind.RECHECK, 1)));
        marked.ifPresent(purpose -> {
            publish(new PaymentUnknown(UUID.randomUUID(), orderId, purpose));
            count("unknown");
        });
        return marked.isPresent();
    }

    boolean refunded(UUID orderId) {
        Optional<Purpose> settled = payments.settle(orderId, PaymentStatus.REFUND_PENDING, PaymentStatus.REFUNDED, null,
                clock.instant());
        settled.ifPresent(purpose -> {
            publish(new PaymentRefunded(UUID.randomUUID(), orderId, purpose));
            count("refunded");
        });
        return settled.isPresent();
    }

    boolean paidOut(UUID purchaseId) {
        if (!payouts.markPaid(purchaseId, clock.instant())) {
            return false;
        }
        publish(new PayoutCompleted(UUID.randomUUID(), purchaseId));
        count("paid_out");
        return true;
    }

    private void count(String outcome) {
        outcomeCounters.get(outcome).increment();
    }

    private void publish(PaymentEvent event) {
        outbox.add(Topics.PAYMENT_EVENTS, PaymentEvent.class, event);
    }
}
