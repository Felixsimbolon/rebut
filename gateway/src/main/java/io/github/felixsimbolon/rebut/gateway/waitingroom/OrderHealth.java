package io.github.felixsimbolon.rebut.gateway.waitingroom;

import java.time.Duration;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * What this instance saw of Order, the signal of the adaptive admission rate. A request only adds to counters in
 * memory; once per window they are added to Redis, where every instance's counts meet.
 */
@Component
public class OrderHealth {

    private static final Logger log = LoggerFactory.getLogger(OrderHealth.class);

    private final RoomStore store;
    private final Duration window;
    private final LongAdder[] buckets = new LongAdder[OrderWindow.bucketCount()];
    private final LongAdder errors = new LongAdder();

    OrderHealth(RoomStore store, WaitingRoomProperties properties) {
        this.store = store;
        this.window = properties.healthWindow();
        for (int i = 0; i < buckets.length; i++) {
            buckets[i] = new LongAdder();
        }
    }

    /**
     * Goes last on the {@code POST /orders} route, so that it times the call to Order alone and never counts an
     * answer the gateway gave itself. The time runs until Order's answer starts; its few bytes of body come after.
     */
    public HandlerFilterFunction<ServerResponse, ServerResponse> measure() {
        return (request, next) -> {
            long started = System.nanoTime();
            try {
                ServerResponse response = next.handle(request);
                record(System.nanoTime() - started, response.statusCode().is5xxServerError());
                return response;
            } catch (ResourceAccessException e) {
                // No answer at all: the 503 or 504 the buyer gets is made further out.
                record(System.nanoTime() - started, true);
                throw e;
            }
        };
    }

    private void record(long nanos, boolean failed) {
        buckets[OrderWindow.bucketOf(nanos / 1_000_000)].increment();
        if (failed) {
            errors.increment();
        }
    }

    /** At a fixed rate, not a fixed delay, so that the flushes do not drift past a whole window now and then. */
    @Scheduled(fixedRateString = "${gateway.waiting-room.health-window}",
            initialDelayString = "${gateway.waiting-room.health-window}")
    void flush() {
        long[] counts = new long[buckets.length];
        for (int i = 0; i < buckets.length; i++) {
            counts[i] = buckets[i].sumThenReset();
        }
        OrderWindow seen = new OrderWindow(counts, errors.sumThenReset());
        if (seen.samples() == 0) {
            return;
        }
        try {
            store.addHealth(seen, window);
        } catch (RuntimeException e) {
            // A lost window only delays one adjustment.
            log.warn("Order's health window could not be stored: {}", e.toString());
        }
    }
}
