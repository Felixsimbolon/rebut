package io.github.felixsimbolon.rebut.payment.payment;

import io.github.felixsimbolon.rebut.payment.jobs.JobKind.Queues;
import io.github.felixsimbolon.rebut.payment.jobs.JobMessage;
import java.util.UUID;
import java.util.function.BiFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Takes jobs off the work queues. The payment row is the truth and a job is only a reminder, so a job that
 * fails here is acknowledged and left to the safety net, which re-sends it when its due date is long past.
 */
@Component
class JobWorkers {

    private static final Logger log = LoggerFactory.getLogger(JobWorkers.class);

    private final JsonMapper json;
    private final ChargeService charges;
    private final RecheckService rechecks;
    private final RefundService refunds;
    private final PayoutService payouts;

    JobWorkers(JsonMapper json, ChargeService charges, RecheckService rechecks, RefundService refunds,
            PayoutService payouts) {
        this.json = json;
        this.charges = charges;
        this.rechecks = rechecks;
        this.refunds = refunds;
        this.payouts = payouts;
    }

    @RabbitListener(queues = Queues.CHARGE)
    void charge(String body) {
        handle(body, charges::retry);
    }

    @RabbitListener(queues = Queues.RECHECK)
    void recheck(String body) {
        handle(body, rechecks::check);
    }

    @RabbitListener(queues = Queues.REFUND)
    void refund(String body) {
        handle(body, refunds::retry);
    }

    @RabbitListener(queues = Queues.PAYOUT)
    void payout(String body) {
        handle(body, payouts::retry);
    }

    private void handle(String body, BiFunction<UUID, Integer, JobResult> work) {
        JobMessage job;
        try {
            job = json.readValue(body, JobMessage.class);
        } catch (JacksonException e) {
            throw new AmqpRejectAndDontRequeueException("Unreadable job: " + body, e);
        }
        JobResult result;
        try {
            result = work.apply(job.orderId(), job.attempt());
        } catch (RuntimeException e) {
            log.error("Job for order {} failed; the safety net will schedule it again", job.orderId(), e);
            return;
        }
        if (result == JobResult.GAVE_UP) {
            throw new AmqpRejectAndDontRequeueException("Gave up on order " + job.orderId());
        }
    }
}
