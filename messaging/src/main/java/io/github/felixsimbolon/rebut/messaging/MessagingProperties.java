package io.github.felixsimbolon.rebut.messaging;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Placeholder defaults until the stage 5 load test gives real numbers. */
@ConfigurationProperties("messaging")
public record MessagingProperties(
        @DefaultValue Outbox outbox,
        @DefaultValue Retry retry,
        @DefaultValue("3") int partitions) {

    public record Outbox(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("100ms") Duration pollInterval,
            @DefaultValue("100") int batchSize,
            @DefaultValue Rabbit rabbit) {

        /** Off unless the service's outbox table has the destination column and a RabbitMQ connection exists. */
        public record Rabbit(
                @DefaultValue("false") boolean enabled,
                @DefaultValue("5s") Duration confirmTimeout) {
        }
    }

    /** How a failing message is retried before it is moved to the dead letter topic. */
    public record Retry(
            @DefaultValue("500ms") Duration initialInterval,
            @DefaultValue("2.0") double multiplier,
            @DefaultValue("10s") Duration maxInterval,
            @DefaultValue("6") int maxRetries) {
    }
}
