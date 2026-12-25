package io.github.felixsimbolon.rebut.order.tickets;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** Turns expired claim codes back into ordinary tickets. Every copy of Order may run it; the UPDATE is one statement. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class TicketSweeper {

    private static final Logger log = LoggerFactory.getLogger(TicketSweeper.class);

    private final Tickets tickets;

    TicketSweeper(Tickets tickets) {
        this.tickets = tickets;
    }

    @Scheduled(fixedDelayString = "${order.tickets.sweep-interval:5s}")
    void sweep() {
        int expired = tickets.expireClaims();
        if (expired > 0) {
            log.info("{} unclaimed transfers expired", expired);
        }
    }
}
