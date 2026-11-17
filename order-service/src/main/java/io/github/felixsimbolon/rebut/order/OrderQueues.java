package io.github.felixsimbolon.rebut.order;

import io.github.felixsimbolon.rebut.contracts.Queues;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Declared here as well as in Notification, so a job published before Notification first starts waits
 * in the queue instead of being dropped. The arguments must match Notification's exactly, or the broker
 * refuses the second declaration.
 */
@Configuration(proxyBeanMethods = false)
class OrderQueues {

    @Bean
    Declarables notificationQueues() {
        return new Declarables(
                QueueBuilder.durable(Queues.NOTIFICATION_JOBS_DLQ).build(),
                QueueBuilder.durable(Queues.NOTIFICATION_JOBS)
                        .deadLetterExchange("")
                        .deadLetterRoutingKey(Queues.NOTIFICATION_JOBS_DLQ)
                        .build());
    }
}
