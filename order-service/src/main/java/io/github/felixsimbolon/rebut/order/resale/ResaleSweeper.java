package io.github.felixsimbolon.rebut.order.resale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** Gives up reservations past their deadline. Order has no Inventory behind a listing, so it keeps its own clock. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class ResaleSweeper {

    private static final Logger log = LoggerFactory.getLogger(ResaleSweeper.class);

    private final Purchases purchases;

    ResaleSweeper(Purchases purchases) {
        this.purchases = purchases;
    }

    @Scheduled(fixedDelayString = "${order.resale.sweep-interval:1s}")
    void sweep() {
        int expired = purchases.expire();
        if (expired > 0) {
            log.info("{} resale reservations expired", expired);
        }
    }
}
