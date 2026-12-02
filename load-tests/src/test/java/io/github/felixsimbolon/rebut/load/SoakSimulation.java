package io.github.felixsimbolon.rebut.load;

import static io.gatling.javaapi.core.CoreDsl.constantUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.rampUsersPerSec;

import java.time.Duration;

/**
 * A moderate constant rate for a long time, to see slow drift: latency creeping up, memory or connections not
 * coming back down, queues that never drain. Stock is sized for the whole run, so it never sells out.
 *
 * Defaults: rate 2 users per second, rampSeconds 60, soakMinutes 30.
 * Short check: -Drate=2 -DrampSeconds=10 -DsoakMinutes=1
 */
public class SoakSimulation extends UserJourneySimulation {

    {
        double rate = doubleProperty("rate", 2);
        Duration ramp = seconds("rampSeconds", 60);
        int minutes = Integer.getInteger("soakMinutes", 30);

        double users = rate / 2 * ramp.toSeconds() + rate * minutes * 60.0;
        plan("soak", users,
                rampUsersPerSec(0.0).to(rate).during(ramp),
                constantUsersPerSec(rate).during(Duration.ofMinutes(minutes)));
    }
}
