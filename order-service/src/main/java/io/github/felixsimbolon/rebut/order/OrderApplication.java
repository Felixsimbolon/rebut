package io.github.felixsimbolon.rebut.order;

import io.github.felixsimbolon.rebut.messaging.MessagingConfiguration;
import io.github.felixsimbolon.rebut.order.orders.StatusPushProperties;
import io.github.felixsimbolon.rebut.order.resale.ResaleProperties;
import io.github.felixsimbolon.rebut.order.stock.StockGateProperties;
import io.github.felixsimbolon.rebut.order.tickets.TicketProperties;
import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

@SpringBootApplication
@EnableConfigurationProperties({OrderProperties.class, StockGateProperties.class, StatusPushProperties.class,
        TicketProperties.class, ResaleProperties.class})
@Import(MessagingConfiguration.class)
public class OrderApplication {

    public static void main(String[] args) {
        SpringApplication.run(OrderApplication.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
