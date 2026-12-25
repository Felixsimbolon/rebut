package io.github.felixsimbolon.rebut.payment.jobs;

import io.github.felixsimbolon.rebut.payment.PaymentProperties;
import io.github.felixsimbolon.rebut.payment.PaymentProperties.Spacing;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Schedules background jobs on RabbitMQ. A job is published to a wait queue whose messages expire after
 * the delay and fall through to the work queue, so no delay plugin is needed.
 */
@Component
public class JobQueues {

    private static final Logger log = LoggerFactory.getLogger(JobQueues.class);

    private static final long CONFIRM_TIMEOUT_MS = 5_000;

    private final RabbitTemplate rabbit;
    private final PaymentProperties properties;
    private final JsonMapper json;

    JobQueues(RabbitTemplate rabbit, PaymentProperties properties, JsonMapper json) {
        this.rabbit = rabbit;
        this.properties = properties;
        this.json = json;
    }

    /** How long to wait before running the given attempt (1 is the first retry after the failure). */
    public Duration delay(JobKind kind, int attempt) {
        Spacing schedule = schedule(kind);
        return switch (attempt) {
            case 1 -> schedule.firstDelay();
            case 2 -> schedule.secondDelay();
            default -> schedule.laterDelay();
        };
    }

    /** A charge retry has no such limit: it stops at the hold deadline. */
    public Duration giveUpAfter(JobKind kind) {
        return switch (kind) {
            case RECHECK -> properties.recheck().giveUpAfter();
            case REFUND -> properties.refund().giveUpAfter();
            case PAYOUT -> properties.payout().giveUpAfter();
            case CHARGE -> throw new IllegalArgumentException("A charge retry stops at the hold deadline");
        };
    }

    /**
     * Publishes the job and waits for the broker to confirm it. Returns false if that failed. The caller
     * has already recorded when the job is due, and the safety net re-publishes a job that never ran.
     */
    public boolean schedule(JobKind kind, UUID orderId, int attempt) {
        String waitQueue = kind.waitQueue(label(delay(kind, attempt)));
        try {
            String body = json.writeValueAsString(new JobMessage(orderId, attempt));
            rabbit.invoke(operations -> {
                operations.convertAndSend("", waitQueue, body);
                operations.waitForConfirmsOrDie(CONFIRM_TIMEOUT_MS);
                return null;
            });
            return true;
        } catch (RuntimeException e) {
            log.error("Could not schedule {} attempt {} for order {}; the safety net will retry", kind, attempt, orderId, e);
            return false;
        }
    }

    Spacing schedule(JobKind kind) {
        return switch (kind) {
            case CHARGE -> properties.chargeRetry();
            case RECHECK -> properties.recheck();
            case REFUND -> properties.refund();
            case PAYOUT -> properties.payout();
        };
    }

    /** Part of a wait queue's name, so a queue's delay is visible in the RabbitMQ console and never changes under its name. */
    static String label(Duration delay) {
        long millis = delay.toMillis();
        return millis % 1000 == 0 ? millis / 1000 + "s" : millis + "ms";
    }
}
