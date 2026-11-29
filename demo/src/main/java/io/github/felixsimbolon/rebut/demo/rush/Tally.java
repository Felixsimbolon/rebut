package io.github.felixsimbolon.rebut.demo.rush;

import java.util.concurrent.atomic.LongAdder;

/** What the gateway answered to this group's POST /orders requests. */
public final class Tally {

    public record View(long accepted, long limited, long forbidden, long unavailable, long other) {
    }

    private final LongAdder accepted = new LongAdder();
    private final LongAdder limited = new LongAdder();
    private final LongAdder forbidden = new LongAdder();
    private final LongAdder unavailable = new LongAdder();
    private final LongAdder other = new LongAdder();

    /** Status 0 stands for no answer at all (connection refused or timed out). */
    public void record(int status) {
        if (status == 202) {
            accepted.increment();
        } else if (status == 429) {
            limited.increment();
        } else if (status == 403) {
            forbidden.increment();
        } else if (status == 0 || status >= 500) {
            unavailable.increment();
        } else {
            other.increment();
        }
    }

    public View view() {
        return new View(accepted.sum(), limited.sum(), forbidden.sum(), unavailable.sum(), other.sum());
    }
}
