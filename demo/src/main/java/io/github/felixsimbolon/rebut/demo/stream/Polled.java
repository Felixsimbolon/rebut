package io.github.felixsimbolon.rebut.demo.stream;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;

/**
 * Reads one source in the background, so a slow or dead source never holds up the stream. The latest attempt is
 * kept either way: its value, or the reason it failed.
 */
final class Polled<T> {

    /** {@code value} may be null when the source answered "nothing here"; {@code ok} is false when it did not answer. */
    record Reading<T>(boolean ok, T value, String error, long startedAtNanos) {
    }

    private final Duration every;
    private final Callable<T> fetch;
    private final BooleanSupplier wanted;
    private volatile Reading<T> latest = new Reading<>(false, null, "not read yet", 0);

    Polled(Duration every, Callable<T> fetch, BooleanSupplier wanted) {
        this.every = every;
        this.fetch = fetch;
        this.wanted = wanted;
    }

    Reading<T> latest() {
        return latest;
    }

    void start(String name) {
        Thread.ofVirtual().name("poll-" + name).start(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    if (wanted.getAsBoolean()) {
                        readOnce();
                    }
                    Thread.sleep(every);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
    }

    private void readOnce() throws InterruptedException {
        long started = System.nanoTime();
        try {
            latest = new Reading<>(true, fetch.call(), null, started);
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            latest = new Reading<>(false, null, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), started);
        }
    }
}
