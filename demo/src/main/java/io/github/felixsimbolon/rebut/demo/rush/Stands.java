package io.github.felixsimbolon.rebut.demo.rush;

import java.util.ArrayList;
import java.util.List;

/** The four stands of the demo stadium and how an event's tickets are split between them. */
public final class Stands {

    public record Stand(String name, int total, long price) {
    }

    private record Share(String name, int percent, long price) {
    }

    // Uneven on purpose: a bigger stand sells more tickets, and the step 2 stadium draws them at different sizes.
    private static final List<Share> SHARES = List.of(
            new Share("North stand", 35, 250_000),
            new Share("East stand", 25, 200_000),
            new Share("South stand", 25, 150_000),
            new Share("West stand", 15, 100_000));

    private Stands() {
    }

    /** Every ticket lands in a stand and every stand gets at least one, as long as there are at least four tickets. */
    public static List<Stand> split(int tickets) {
        List<Stand> stands = new ArrayList<>();
        int given = 0;
        for (Share share : SHARES) {
            int total = Math.max(1, tickets * share.percent / 100);
            stands.add(new Stand(share.name, total, share.price));
            given += total;
        }
        Stand first = stands.get(0);
        stands.set(0, new Stand(first.name, first.total + (tickets - given), first.price));
        return stands;
    }
}
