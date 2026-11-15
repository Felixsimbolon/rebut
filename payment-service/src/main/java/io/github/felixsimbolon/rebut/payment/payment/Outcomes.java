package io.github.felixsimbolon.rebut.payment.payment;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentRefunded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentUnknown;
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
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The ways a payment changes status, each paired with the event that tells Order. Run inside a transaction:
 * the change and the event are saved together. An event is added only if this call really made the change.
 */
@Component
class Outcomes {

    private final Payments payments;
    private final Outbox outbox;
    private final JobQueues jobs;
    private final Clock clock;
    private final Map<String, Counter> outcomeCounters = new HashMap<>();

    Outcomes(Payments payments, Outbox outbox, JobQueues jobs, Clock clock, MeterRegistry metrics) {
        this.payments = payments;
        this.outbox = outbox;
        this.jobs = jobs;
        this.clock = clock;
        for (String outcome : List.of("succeeded", "declined", "bank_unavailable", "too_late", "unknown", "refunded")) {
            outcomeCounters.put(outcome, Counter.builder("payment.outcomes")
                    .description("Payments that reached an outcome, counted once per status change")
                    .tag("outcome", outcome)
                    .register(metrics));
        }
    }

    boolean succeeded(UUID orderId, PaymentStatus from) {
        if (!payments.settle(orderId, from, PaymentStatus.SUCCEEDED, null, clock.instant())) {
            return false;
        }
        publish(new PaymentSucceeded(UUID.randomUUID(), orderId));
        count("succeeded");
        return true;
    }

    boolean failed(UUID orderId, PaymentStatus from, PaymentFailed.Reason reason) {
        if (!payments.settle(orderId, from, PaymentStatus.FAILED, reason.name(), clock.instant())) {
            return false;
        }
        publish(new PaymentFailed(UUID.randomUUID(), orderId, reason));
        count(reason.name().toLowerCase(Locale.ROOT));
        return true;
    }

    /** The payment row was created already FAILED, so only the event is left to add. */
    void tooLate(UUID orderId) {
        publish(new PaymentFailed(UUID.randomUUID(), orderId, PaymentFailed.Reason.TOO_LATE));
        count("too_late");
    }

    /** Leaves CHARGING for UNKNOWN. The caller schedules the first re-check once this has committed. */
    boolean unknown(UUID orderId) {
        Instant now = clock.instant();
        if (!payments.markUnknown(orderId, now, now.plus(jobs.delay(JobKind.RECHECK, 1)))) {
            return false;
        }
        publish(new PaymentUnknown(UUID.randomUUID(), orderId));
        count("unknown");
        return true;
    }

    boolean refunded(UUID orderId) {
        if (!payments.settle(orderId, PaymentStatus.REFUND_PENDING, PaymentStatus.REFUNDED, null, clock.instant())) {
            return false;
        }
        publish(new PaymentRefunded(UUID.randomUUID(), orderId));
        count("refunded");
        return true;
    }

    private void count(String outcome) {
        outcomeCounters.get(outcome).increment();
    }

    private void publish(PaymentEvent event) {
        outbox.add(Topics.PAYMENT_EVENTS, PaymentEvent.class, event);
    }
}
