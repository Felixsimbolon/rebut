package io.github.felixsimbolon.rebut.order.stock;

import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * One failed or slow Redis call only lets that request through; after several in a row Redis is left alone for the
 * retry interval, so an outage does not make every request wait for the timeout. The gateway's rate limiter counts the same way.
 */
final class FailureRun {

    private final int failuresToSkip;
    private final long retryIntervalNanos;
    private final LongSupplier nanos;
    private final Object lock = new Object();
    private volatile long retryAtNanos;
    private volatile int failuresInARow;
    private long lastFailureNanos;

    FailureRun(int failuresToSkip, Duration retryInterval, LongSupplier nanos) {
        this.failuresToSkip = failuresToSkip;
        this.retryIntervalNanos = retryInterval.toNanos();
        this.nanos = nanos;
        this.retryAtNanos = nanos.getAsLong();
    }

    long now() {
        return nanos.getAsLong();
    }

    /** False while the failures in a row are still inside the retry interval. */
    boolean mayTry() {
        return nanos.getAsLong() - retryAtNanos >= 0;
    }

    void success() {
        if (failuresInARow != 0) {
            synchronized (lock) {
                failuresInARow = 0;
            }
        }
    }

    /**
     * Calls already in flight when a failure was counted belong to the same incident, such as a pause that times
     * them all out together, so only a call that began after the last counted failure adds to the run.
     *
     * @return true when this failure made the run long enough to switch Redis off for the retry interval
     */
    boolean failure(long startedNanos) {
        synchronized (lock) {
            if (failuresInARow > 0 && startedNanos - lastFailureNanos < 0) {
                return false;
            }
            lastFailureNanos = nanos.getAsLong();
            failuresInARow++;
            if (failuresInARow >= failuresToSkip) {
                retryAtNanos = lastFailureNanos + retryIntervalNanos;
                return true;
            }
            return false;
        }
    }
}
