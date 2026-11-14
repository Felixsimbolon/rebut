package io.github.felixsimbolon.rebut.inventory.hold;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnBooleanProperty(name = "inventory.sweeper.enabled", matchIfMissing = true)
class SweeperSchedule {

    private final HoldSweeper sweeper;

    SweeperSchedule(HoldSweeper sweeper) {
        this.sweeper = sweeper;
    }

    @Scheduled(fixedDelayString = "${inventory.sweeper.interval}")
    void sweep() {
        sweeper.sweepAll();
    }
}
