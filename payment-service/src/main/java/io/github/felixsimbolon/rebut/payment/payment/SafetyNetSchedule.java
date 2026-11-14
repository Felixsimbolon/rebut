package io.github.felixsimbolon.rebut.payment.payment;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnBooleanProperty(name = "payment.safety-net.enabled", matchIfMissing = true)
class SafetyNetSchedule {

    private final SafetyNet safetyNet;

    SafetyNetSchedule(SafetyNet safetyNet) {
        this.safetyNet = safetyNet;
    }

    @Scheduled(fixedDelayString = "${payment.safety-net.interval:10s}")
    void run() {
        safetyNet.run();
    }
}
