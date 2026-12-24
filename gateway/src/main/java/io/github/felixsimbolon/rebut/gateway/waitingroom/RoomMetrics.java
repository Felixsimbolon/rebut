package io.github.felixsimbolon.rebut.gateway.waitingroom;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

@Component
class RoomMetrics {

    private final MeterRegistry registry;
    private final Counter joined;
    private final Counter admitted;
    private final Counter admittedSeen;
    private final Counter soldOutRemoved;
    private final Counter skippedAbandoned;
    private final Counter redisFailures;
    private final Counter redisTimeouts;
    private final Counter missingToken;
    private final Counter invalidToken;
    private final Map<String, AtomicLong> queueLengths = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> rates = new ConcurrentHashMap<>();

    RoomMetrics(MeterRegistry registry) {
        this.registry = registry;
        joined = Counter.builder("gateway.waitingroom.joined")
                .description("Buyers who entered a queue; joining again while queued is not counted").register(registry);
        admitted = Counter.builder("gateway.waitingroom.admitted")
                .description("Buyers given an admission token by this instance").register(registry);
        admittedSeen = Counter.builder("gateway.waitingroom.admitted_seen")
                .description("Buyers who read their admission token for the first time, to set against admitted")
                .register(registry);
        soldOutRemoved = Counter.builder("gateway.waitingroom.sold_out_removed")
                .description("Queued buyers taken out of the queue when they were told SOLD_OUT").register(registry);
        skippedAbandoned = Counter.builder("gateway.waitingroom.skipped_abandoned")
                .description("Queued buyers removed because they stopped polling").register(registry);
        redisFailures = Counter.builder("gateway.waitingroom.redis_failures")
                .description("Waiting room calls that Redis did not answer").register(registry);
        redisTimeouts = Counter.builder("gateway.waitingroom.redis_timeouts")
                .description("Waiting room calls that failed because Redis answered after the command timeout, "
                        + "counted in redis_failures too").register(registry);
        missingToken = rejected("missing");
        invalidToken = rejected("invalid");
    }

    void joined() {
        joined.increment();
    }

    void admitted(int count) {
        admitted.increment(count);
    }

    void admittedSeen() {
        admittedSeen.increment();
    }

    void soldOutRemoved() {
        soldOutRemoved.increment();
    }

    void skippedAbandoned(int count) {
        skippedAbandoned.increment(count);
    }

    void redisFailure() {
        redisFailures.increment();
    }

    void redisTimeout() {
        redisTimeouts.increment();
    }

    void tokenRejected(String reason) {
        ("missing".equals(reason) ? missingToken : invalidToken).increment();
    }

    void queueLength(String eventId, long length) {
        queueLengths.computeIfAbsent(eventId, id -> {
            AtomicLong value = new AtomicLong();
            Gauge.builder("gateway.waitingroom.queue_length", value, AtomicLong::get)
                    .description("Buyers waiting in an open room, as last seen by this instance's admitter")
                    .tag("event", id).register(registry);
            return value;
        }).set(length);
    }

    void rate(String eventId, int rate) {
        rates.computeIfAbsent(eventId, id -> {
            AtomicLong value = new AtomicLong();
            Gauge.builder("gateway.waitingroom.rate", value, AtomicLong::get)
                    .description("Buyers an open room lets in per second, as this instance last saw or set it")
                    .tag("event", id).register(registry);
            return value;
        }).set(rate);
    }

    void rateChanged(String eventId, String direction) {
        Counter.builder("gateway.waitingroom.rate_changes")
                .description("Times this instance raised or lowered an adaptive room's rate")
                .tag("event", eventId).tag("direction", direction).register(registry).increment();
    }

    void roomClosed(String eventId) {
        if (queueLengths.remove(eventId) != null) {
            remove("gateway.waitingroom.queue_length", eventId);
        }
        if (rates.remove(eventId) != null) {
            remove("gateway.waitingroom.rate", eventId);
            remove("gateway.waitingroom.rate_changes", eventId);
        }
    }

    private void remove(String name, String eventId) {
        registry.find(name).tag("event", eventId).meters().forEach(registry::remove);
    }

    private Counter rejected(String reason) {
        return Counter.builder("gateway.waitingroom.tokens_rejected")
                .description("POST /orders refused for a roomed category because of the admission token")
                .tag("reason", reason).register(registry);
    }
}
