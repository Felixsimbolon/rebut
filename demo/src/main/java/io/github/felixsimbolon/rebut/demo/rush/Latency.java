package io.github.felixsimbolon.rebut.demo.rush;

import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.LongAccumulator;

/** How long this group's POST /orders requests took from sent to answered, or to failed or timed out. */
public final class Latency {

    /** All values are whole milliseconds; null when nothing was recorded. */
    public record View(long count, Long p50, Long p95, Long max) {
    }

    // Log-scale buckets: exact below 32 ms, then 16 steps per doubling, so a percentile is off by 4.4% at most; max is exact.
    private static final int EXACT = 32;
    private static final int STEPS = 16;
    private static final long CAP_MILLIS = 600_000;
    private static final int BUCKETS = EXACT + STEPS * 15;

    private final AtomicLongArray counts = new AtomicLongArray(BUCKETS);
    private final LongAccumulator max = new LongAccumulator(Math::max, -1);

    public void record(long nanos) {
        long millis = Math.min(CAP_MILLIS, Math.max(0, nanos / 1_000_000));
        counts.incrementAndGet(bucket(millis));
        max.accumulate(millis);
    }

    /** Readers copy the counts once and work on the copy, so recording is never blocked. */
    public View view() {
        long[] copy = new long[BUCKETS];
        long total = 0;
        for (int i = 0; i < BUCKETS; i++) {
            copy[i] = counts.get(i);
            total += copy[i];
        }
        long top = max.get();
        if (total == 0 || top < 0) {
            return new View(0, null, null, null);
        }
        return new View(total, Math.min(top, percentile(copy, total, 0.50)), Math.min(top, percentile(copy, total, 0.95)), top);
    }

    private static long percentile(long[] copy, long total, double fraction) {
        long rank = (long) Math.ceil(fraction * total);
        long seen = 0;
        for (int i = 0; i < BUCKETS; i++) {
            seen += copy[i];
            if (seen >= rank) {
                return upperEdge(i);
            }
        }
        return upperEdge(BUCKETS - 1);
    }

    private static int bucket(long millis) {
        if (millis < EXACT) {
            return (int) millis;
        }
        int step = (int) Math.floor(STEPS * Math.log((double) millis / EXACT) / Math.log(2));
        return Math.min(BUCKETS - 1, EXACT + step);
    }

    /** The largest whole millisecond that falls in the bucket. */
    private static long upperEdge(int bucket) {
        if (bucket < EXACT) {
            return bucket;
        }
        return (long) Math.ceil(EXACT * Math.pow(2, (bucket - EXACT + 1) / (double) STEPS)) - 1;
    }
}
