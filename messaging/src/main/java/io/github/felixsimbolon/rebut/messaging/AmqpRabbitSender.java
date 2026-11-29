package io.github.felixsimbolon.rebut.messaging;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

/**
 * Publishes to the default exchange by queue name. A confirm alone is not enough: the broker also
 * confirms a message it dropped because no queue matched, so a returned message counts as a failure.
 */
class AmqpRabbitSender implements RabbitSender {

    private final RabbitTemplate rabbit;
    private final Duration confirmTimeout;

    AmqpRabbitSender(ConnectionFactory connectionFactory, Duration confirmTimeout) {
        // Without these the broker silently drops what it cannot route and nothing is ever confirmed.
        if (connectionFactory instanceof CachingConnectionFactory caching
                && !(caching.isPublisherConfirms() && caching.isPublisherReturns())) {
            throw new IllegalStateException("The outbox needs spring.rabbitmq.publisher-confirm-type=correlated "
                    + "and spring.rabbitmq.publisher-returns=true");
        }
        this.rabbit = new RabbitTemplate(connectionFactory);
        this.rabbit.setMandatory(true);
        this.confirmTimeout = confirmTimeout;
    }

    @Override
    public void sendAll(List<Job> jobs) {
        List<CorrelationData> pending = new ArrayList<>();
        for (Job job : jobs) {
            var correlation = new CorrelationData(UUID.randomUUID().toString());
            rabbit.convertAndSend("", job.queue(), job.body(), withTraceparent(job.traceparent()), correlation);
            pending.add(correlation);
        }
        long deadline = System.nanoTime() + confirmTimeout.toNanos();
        for (CorrelationData correlation : pending) {
            CorrelationData.Confirm confirm = await(correlation, deadline);
            if (!confirm.ack()) {
                throw new IllegalStateException("RabbitMQ refused the job: " + confirm.reason());
            }
            if (correlation.getReturned() != null) {
                throw new IllegalStateException("RabbitMQ has no queue named " + correlation.getReturned().getRoutingKey());
            }
        }
    }

    static MessagePostProcessor withTraceparent(String traceparent) {
        return message -> {
            if (traceparent != null) {
                message.getMessageProperties().setHeader(Traces.HEADER, traceparent);
            }
            return message;
        };
    }

    private static CorrelationData.Confirm await(CorrelationData correlation, long deadline) {
        try {
            long remaining = Math.max(0, deadline - System.nanoTime());
            return correlation.getFuture().get(remaining, TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for RabbitMQ to confirm", e);
        } catch (Exception e) {
            throw new IllegalStateException("RabbitMQ did not confirm the job in time", e);
        }
    }
}
