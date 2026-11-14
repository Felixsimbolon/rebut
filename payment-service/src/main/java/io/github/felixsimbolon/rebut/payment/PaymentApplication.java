package io.github.felixsimbolon.rebut.payment;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.messaging.MessagingConfiguration;
import io.github.felixsimbolon.rebut.messaging.MessagingProperties;
import java.time.Clock;
import java.util.stream.Stream;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaAdmin;

@SpringBootApplication
@EnableConfigurationProperties(PaymentProperties.class)
@Import(MessagingConfiguration.class)
public class PaymentApplication {

    public static void main(String[] args) {
        SpringApplication.run(PaymentApplication.class, args);
    }

    // The hold deadline and every job date use the application clock, so tests can move time forward.
    // This assumes every instance's clock is kept in sync (NTP).
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    KafkaAdmin.NewTopics paymentTopics(MessagingProperties messaging) {
        return new KafkaAdmin.NewTopics(Stream.of(
                        MessagingConfiguration.topicWithDeadLetter(Topics.PAYMENT_COMMANDS, messaging),
                        MessagingConfiguration.topicWithDeadLetter(Topics.PAYMENT_EVENTS, messaging))
                .flatMap(Stream::of)
                .toArray(NewTopic[]::new));
    }
}
