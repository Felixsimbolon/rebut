package io.github.felixsimbolon.rebut.demo.rush;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicIntegerArray;

/** How many buyers are in each step of the way. A buyer is in exactly one phase at a time. */
public final class Phases {

    public enum Phase {
        SCHEDULED("scheduled"), QUEUED("queued"), ORDERING("ordering"), PAYING("paying"), DONE("done"), LEFT("left");

        final String key;

        Phase(String key) {
            this.key = key;
        }
    }

    private final AtomicIntegerArray counts = new AtomicIntegerArray(Phase.values().length);

    public Phases(int buyers) {
        counts.set(Phase.SCHEDULED.ordinal(), buyers);
    }

    /** Moves one buyer and returns the new phase, so a caller can keep it in one variable. */
    public Phase move(Phase from, Phase to) {
        if (from != to) {
            counts.decrementAndGet(from.ordinal());
            counts.incrementAndGet(to.ordinal());
        }
        return to;
    }

    public Map<String, Integer> view() {
        Map<String, Integer> view = new LinkedHashMap<>();
        for (Phase phase : Phase.values()) {
            view.put(phase.key, counts.get(phase.ordinal()));
        }
        return view;
    }
}
