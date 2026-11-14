package io.github.felixsimbolon.rebut.order;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.messaging.MessagingConfiguration;
import io.github.felixsimbolon.rebut.messaging.MessagingProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaAdmin;

/** Declared here as well as in Inventory and Payment, so any service can start first. */
@Configuration(proxyBeanMethods = false)
class OrderTopics {

    @Bean
    KafkaAdmin.NewTopics inventoryCommandTopics(MessagingProperties properties) {
        return new KafkaAdmin.NewTopics(MessagingConfiguration.topicWithDeadLetter(Topics.INVENTORY_COMMANDS, properties));
    }

    @Bean
    KafkaAdmin.NewTopics inventoryEventTopics(MessagingProperties properties) {
        return new KafkaAdmin.NewTopics(MessagingConfiguration.topicWithDeadLetter(Topics.INVENTORY_EVENTS, properties));
    }

    @Bean
    KafkaAdmin.NewTopics paymentCommandTopics(MessagingProperties properties) {
        return new KafkaAdmin.NewTopics(MessagingConfiguration.topicWithDeadLetter(Topics.PAYMENT_COMMANDS, properties));
    }

    @Bean
    KafkaAdmin.NewTopics paymentEventTopics(MessagingProperties properties) {
        return new KafkaAdmin.NewTopics(MessagingConfiguration.topicWithDeadLetter(Topics.PAYMENT_EVENTS, properties));
    }
}
