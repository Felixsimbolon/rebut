package io.github.felixsimbolon.rebut.load;

import static io.gatling.javaapi.core.CoreDsl.incrementUsersPerSec;

/**
 * Beyond the expected load: the arrival rate rises by -DstepRate users per second for each of -Dlevels levels, each
 * level lasting -DlevelSeconds with a ramp of -DrampSeconds between levels, starting at -DstartRate. The point is
 * to see at which level errors or latency start to climb, so the thresholds may be crossed on purpose.
 *
 * Defaults: startRate 2, stepRate 2, levels 5, levelSeconds 60, rampSeconds 15 (the top level is 10 users per second).
 * Short check: -DstartRate=2 -DstepRate=2 -Dlevels=3 -DlevelSeconds=10 -DrampSeconds=5
 */
public class StressSimulation extends UserJourneySimulation {

    {
        double start = doubleProperty("startRate", 2);
        double step = doubleProperty("stepRate", 2);
        int levels = Integer.getInteger("levels", 5);
        long levelSeconds = seconds("levelSeconds", 60).toSeconds();
        long rampSeconds = seconds("rampSeconds", 15).toSeconds();

        double users = 0;
        for (int i = 0; i < levels; i++) {
            double rate = start + step * i;
            users += rate * levelSeconds;
            // The ramp after a level climbs from its rate to the next one, so it adds the average of the two.
            if (i < levels - 1) {
                users += (rate + step / 2) * rampSeconds;
            }
        }
        plan("stress", users, incrementUsersPerSec(step)
                .times(levels)
                .eachLevelLasting(seconds("levelSeconds", 60))
                .separatedByRampsLasting(seconds("rampSeconds", 15))
                .startingFrom(start));
    }
}
