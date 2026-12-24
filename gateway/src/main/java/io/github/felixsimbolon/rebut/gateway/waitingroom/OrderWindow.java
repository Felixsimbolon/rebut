package io.github.felixsimbolon.rebut.gateway.waitingroom;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * How Order answered the forwarded {@code POST /orders} of one time window: a latency histogram and the number of
 * failures. Histograms from several gateway instances add up bucket by bucket, which percentiles would not.
 *
 * @param buckets counts per latency bucket; bucket i holds answers up to {@code BOUNDS_MS[i]}, the last one the rest
 * @param errors  answers that were 5xx, timeouts and connections that failed; each is in a bucket too
 */
record OrderWindow(long[] buckets, long errors) {

    static final long[] BOUNDS_MS = {5, 10, 25, 50, 75, 100, 150, 200, 300, 500, 750, 1000, 1500, 2000, 3000, 5000,
            7500, 10_000, 15_000, 30_000, 60_000};

    private static final String ERRORS = "errors";

    static int bucketCount() {
        return BOUNDS_MS.length + 1;
    }

    static int bucketOf(long millis) {
        int at = Arrays.binarySearch(BOUNDS_MS, millis);
        return at >= 0 ? at : -at - 1;
    }

    /** From the field names a window has in Redis; a missing bucket counts as zero. */
    static OrderWindow of(Map<String, String> fields) {
        long[] buckets = new long[bucketCount()];
        for (int i = 0; i < buckets.length; i++) {
            buckets[i] = Long.parseLong(fields.getOrDefault("b" + i, "0"));
        }
        return new OrderWindow(buckets, Long.parseLong(fields.getOrDefault(ERRORS, "0")));
    }

    /** The non-zero counts, under the names {@link #of} reads. */
    Map<String, Long> fields() {
        Map<String, Long> fields = new LinkedHashMap<>();
        for (int i = 0; i < buckets.length; i++) {
            if (buckets[i] > 0) {
                fields.put("b" + i, buckets[i]);
            }
        }
        if (errors > 0) {
            fields.put(ERRORS, errors);
        }
        return fields;
    }

    long samples() {
        return Arrays.stream(buckets).sum();
    }

    /**
     * The upper bound of the bucket that holds the 95th percentile answer (nearest rank), so never lower than the
     * true value; 0 without answers, and one more than the last bound for anything above it.
     */
    long p95Ms() {
        long rank = Math.ceilDiv(samples() * 95, 100);
        long seen = 0;
        for (int i = 0; i < buckets.length && rank > 0; i++) {
            seen += buckets[i];
            if (seen >= rank) {
                return i < BOUNDS_MS.length ? BOUNDS_MS[i] : BOUNDS_MS[BOUNDS_MS.length - 1] + 1;
            }
        }
        return 0;
    }

    double errorShare() {
        long samples = samples();
        return samples == 0 ? 0 : (double) errors / samples;
    }
}
