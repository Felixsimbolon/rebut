package io.github.felixsimbolon.rebut.payment;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;

/**
 * Every test class using this shares one Spring context and one set of containers.
 * Waits are short so a retry cycle takes a second, not a minute. The scheduled safety net is off;
 * tests run it by hand after moving the clock. The circuit stays open for 30 s once tripped.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(properties = {
        "payment.bank.call-timeout=300ms",
        "payment.bank.retry.pause=50ms",
        "payment.bank.circuit-breaker.open-for=30s",
        "payment.charge-retry.first-delay=200ms",
        "payment.charge-retry.second-delay=300ms",
        "payment.charge-retry.later-delay=400ms",
        "payment.recheck.first-delay=200ms",
        "payment.recheck.second-delay=300ms",
        "payment.recheck.later-delay=400ms",
        "payment.refund.first-delay=200ms",
        "payment.refund.second-delay=300ms",
        "payment.refund.later-delay=400ms",
        "payment.payout.first-delay=200ms",
        "payment.payout.second-delay=300ms",
        "payment.payout.later-delay=400ms",
        "payment.safety-net.enabled=false"
})
@AutoConfigureMockMvc
@Import(TestInfrastructure.class)
public @interface PaymentTest {
}
