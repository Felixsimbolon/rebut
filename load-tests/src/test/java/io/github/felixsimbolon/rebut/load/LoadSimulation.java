package io.github.felixsimbolon.rebut.load;

import static io.gatling.javaapi.core.CoreDsl.constantUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.rampUsersPerSec;

import io.gatling.javaapi.core.OpenInjectionStep;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Expected load: the arrival rate climbs in stages from -DstartRate to -DtargetRate users per second over
 * -DrampSeconds, then stays at the target for -DholdSeconds.
 *
 * Defaults: startRate 1, targetRate 5, rampStages 3, rampSeconds 60, holdSeconds 300.
 * Short check: -DtargetRate=3 -DrampSeconds=15 -DholdSeconds=15
 */
public class LoadSimulation extends UserJourneySimulation {

    {
        double start = doubleProperty("startRate", 1);
        double target = doubleProperty("targetRate", 5);
        int stages = Integer.getInteger("rampStages", 3);
        Duration ramp = seconds("rampSeconds", 60);
        Duration hold = seconds("holdSeconds", 300);
        // Gatling rejects a step shorter than a second.
        Duration perStage = Duration.ofMillis(Math.max(1000, ramp.toMillis() / stages));

        List<OpenInjectionStep> steps = new ArrayList<>();
        double from = start;
        for (int i = 1; i <= stages; i++) {
            double to = start + (target - start) * i / stages;
            steps.add(rampUsersPerSec(from).to(to).during(perStage));
            from = to;
        }
        steps.add(constantUsersPerSec(target).during(hold));

        double users = (start + target) / 2 * perStage.toSeconds() * stages + target * hold.toSeconds();
        plan("load", users, steps.toArray(new OpenInjectionStep[0]));
    }
}
