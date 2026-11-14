package io.github.felixsimbolon.rebut.payment.jobs;

import java.util.ArrayList;
import java.util.List;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class JobsConfiguration {

    /** Expired messages and rejected ones are routed through the default exchange, by queue name. */
    private static final String DEFAULT_EXCHANGE = "";

    @Bean
    Declarables paymentJobQueues(JobQueues jobs) {
        List<Declarable> queues = new ArrayList<>();
        for (JobKind kind : JobKind.values()) {
            queues.add(QueueBuilder.durable(kind.deadLetterQueue()).build());
            queues.add(QueueBuilder.durable(kind.queue())
                    .deadLetterExchange(DEFAULT_EXCHANGE)
                    .deadLetterRoutingKey(kind.deadLetterQueue())
                    .build());
            for (int attempt = 1; attempt <= 3; attempt++) {
                Queue wait = waitQueue(jobs, kind, attempt);
                if (queues.stream().noneMatch(q -> q instanceof Queue existing && existing.getName().equals(wait.getName()))) {
                    queues.add(wait);
                }
            }
        }
        return new Declarables(queues);
    }

    private static Queue waitQueue(JobQueues jobs, JobKind kind, int attempt) {
        var delay = jobs.delay(kind, attempt);
        return QueueBuilder.durable(kind.waitQueue(JobQueues.label(delay)))
                .ttl((int) delay.toMillis())
                .deadLetterExchange(DEFAULT_EXCHANGE)
                .deadLetterRoutingKey(kind.queue())
                .build();
    }
}
