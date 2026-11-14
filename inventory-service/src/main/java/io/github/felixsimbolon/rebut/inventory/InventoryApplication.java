package io.github.felixsimbolon.rebut.inventory;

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
@EnableConfigurationProperties(InventoryProperties.class)
@Import(MessagingConfiguration.class)
public class InventoryApplication {

    public static void main(String[] args) {
        SpringApplication.run(InventoryApplication.class, args);
    }

    // Deadlines use the application clock, not Postgres now(), so tests can move time forward.
    // This assumes every instance's clock is kept in sync (NTP).
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    KafkaAdmin.NewTopics inventoryTopics(MessagingProperties messaging) {
        return new KafkaAdmin.NewTopics(Stream.of(
                        MessagingConfiguration.topicWithDeadLetter(Topics.INVENTORY_COMMANDS, messaging),
                        MessagingConfiguration.topicWithDeadLetter(Topics.INVENTORY_EVENTS, messaging))
                .flatMap(Stream::of)
                .toArray(NewTopic[]::new));
    }
}
