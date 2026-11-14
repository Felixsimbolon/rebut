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
import java.time.Clock;
import java.time.Instant;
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

    Outcomes(Payments payments, Outbox outbox, JobQueues jobs, Clock clock) {
        this.payments = payments;
        this.outbox = outbox;
        this.jobs = jobs;
        this.clock = clock;
    }

    boolean succeeded(UUID orderId, PaymentStatus from) {
        if (!payments.settle(orderId, from, PaymentStatus.SUCCEEDED, null, clock.instant())) {
            return false;
        }
        publish(new PaymentSucceeded(UUID.randomUUID(), orderId));
        return true;
    }

    boolean failed(UUID orderId, PaymentStatus from, PaymentFailed.Reason reason) {
        if (!payments.settle(orderId, from, PaymentStatus.FAILED, reason.name(), clock.instant())) {
            return false;
        }
        publish(new PaymentFailed(UUID.randomUUID(), orderId, reason));
        return true;
    }

    /** The payment row was created already FAILED, so only the event is left to add. */
    void tooLate(UUID orderId) {
        publish(new PaymentFailed(UUID.randomUUID(), orderId, PaymentFailed.Reason.TOO_LATE));
    }

    /** Leaves CHARGING for UNKNOWN. The caller schedules the first re-check once this has committed. */
    boolean unknown(UUID orderId) {
        Instant now = clock.instant();
        if (!payments.markUnknown(orderId, now, now.plus(jobs.delay(JobKind.RECHECK, 1)))) {
            return false;
        }
        publish(new PaymentUnknown(UUID.randomUUID(), orderId));
        return true;
    }

    boolean refunded(UUID orderId) {
        if (!payments.settle(orderId, PaymentStatus.REFUND_PENDING, PaymentStatus.REFUNDED, null, clock.instant())) {
            return false;
        }
        publish(new PaymentRefunded(UUID.randomUUID(), orderId));
        return true;
    }

    private void publish(PaymentEvent event) {
        outbox.add(Topics.PAYMENT_EVENTS, PaymentEvent.class, event);
    }
}
