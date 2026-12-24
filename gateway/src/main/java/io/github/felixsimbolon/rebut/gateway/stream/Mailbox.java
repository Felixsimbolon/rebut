package io.github.felixsimbolon.rebut.gateway.stream;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * What is waiting to be written to one stream. Whoever has news only drops it here, so a slow client holds up its own
 * stream's thread and nobody else's.
 */
final class Mailbox<T> {

    private static final Object CLOSED = new Object();

    private final BlockingQueue<Object> queue;
    private volatile boolean closed;

    Mailbox(int capacity) {
        queue = new LinkedBlockingQueue<>(capacity);
    }

    /** Dropped when the reader is far behind; every stream learns the current state again by other means. */
    void offer(T message) {
        queue.offer(message);
    }

    /** Wakes the reader and tells it to end. */
    void close() {
        closed = true;
        queue.clear();
        queue.offer(CLOSED);
    }

    boolean closed() {
        return closed;
    }

    /** The next message, or null when none came in time or the mailbox was closed. */
    @SuppressWarnings("unchecked")
    T await(long nanos) throws InterruptedException {
        Object next = queue.poll(nanos, TimeUnit.NANOSECONDS);
        return next == CLOSED ? null : (T) next;
    }
}
