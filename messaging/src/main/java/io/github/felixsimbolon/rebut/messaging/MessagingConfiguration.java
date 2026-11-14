package io.github.felixsimbolon.rebut.messaging;

import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.DeserializationException;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;
import org.apache.kafka.clients.admin.NewTopic;

/**
 * Imported by each service that sends or receives messages. The service's own migrations
 * must create the outbox and inbox tables (see the outbox_inbox migration in each service).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MessagingProperties.class)
public class MessagingConfiguration {

    public static final String DEAD_LETTER_SUFFIX = ".dlt";

    @Bean
    Outbox outbox(JdbcClient jdbc, JsonMapper json) {
        return new Outbox(jdbc, json);
    }

    @Bean
    Inbox inbox(JdbcClient jdbc) {
        return new Inbox(jdbc);
    }

    @Bean
    OutboxPublisher outboxPublisher(JdbcClient jdbc, TransactionTemplate tx, KafkaTemplate<String, String> kafka,
            MessagingProperties properties) {
        return new OutboxPublisher(jdbc, tx, kafka, properties.outbox().batchSize());
    }

    /** Retries a failing message with growing pauses, then parks it on "<topic>.dlt" so the partition can move on. */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafka, MessagingProperties properties) {
        var recoverer = new DeadLetterPublishingRecoverer(kafka,
                (record, exception) -> new TopicPartition(record.topic() + DEAD_LETTER_SUFFIX, -1));
        MessagingProperties.Retry retry = properties.retry();
        var backOff = new ExponentialBackOff(retry.initialInterval().toMillis(), retry.multiplier());
        backOff.setMaxInterval(retry.maxInterval().toMillis());
        backOff.setMaxAttempts(retry.maxRetries());
        var handler = new DefaultErrorHandler(recoverer, backOff);
        // Unreadable JSON will not become readable on a retry.
        handler.addNotRetryableExceptions(JacksonException.class, DeserializationException.class);
        return handler;
    }

    /** Declares a topic and its dead letter topic. Declaring one that exists is a no-op. */
    public static NewTopic[] topicWithDeadLetter(String name, MessagingProperties properties) {
        return new NewTopic[] {
                TopicBuilder.name(name).partitions(properties.partitions()).replicas(1).build(),
                TopicBuilder.name(name + DEAD_LETTER_SUFFIX).partitions(1).replicas(1).build()
        };
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnBooleanProperty(name = "messaging.outbox.enabled", matchIfMissing = true)
    static class OutboxSchedule {

        private final OutboxPublisher publisher;

        OutboxSchedule(OutboxPublisher publisher) {
            this.publisher = publisher;
        }

        @Scheduled(fixedDelayString = "${messaging.outbox.poll-interval:100ms}")
        void publish() {
            publisher.publishAll();
        }
    }
}
