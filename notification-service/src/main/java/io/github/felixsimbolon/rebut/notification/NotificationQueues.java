package io.github.felixsimbolon.rebut.notification;

import io.github.felixsimbolon.rebut.contracts.Queues;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Order declares the same queues, so a job sent before this service first starts is kept. The arguments
 * must match Order's exactly, or the broker refuses the second declaration.
 */
@Configuration(proxyBeanMethods = false)
class NotificationQueues {

    @Bean
    Declarables jobQueues() {
        return new Declarables(
                QueueBuilder.durable(Queues.NOTIFICATION_JOBS_DLQ).build(),
                QueueBuilder.durable(Queues.NOTIFICATION_JOBS)
                        .deadLetterExchange("")
                        .deadLetterRoutingKey(Queues.NOTIFICATION_JOBS_DLQ)
                        .build());
    }
}
