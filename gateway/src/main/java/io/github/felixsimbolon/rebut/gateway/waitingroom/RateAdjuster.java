package io.github.felixsimbolon.rebut.gateway.waitingroom;

import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Moves the rate of an adaptive room. Only the instance that admitted for a tick asks, and Redis hands the last
 * window to one ask per interval, so more gateways do not mean more steps.
 */
@Component
class RateAdjuster {

    private static final Logger log = LoggerFactory.getLogger(RateAdjuster.class);

    private final RoomStore store;
    private final RoomMetrics metrics;
    private final WaitingRoomProperties properties;

    RateAdjuster(RoomStore store, RoomMetrics metrics, WaitingRoomProperties properties) {
        this.store = store;
        this.metrics = metrics;
        this.properties = properties;
    }

    void adjustIfDue(String eventId, RoomStore.RoomStatus room) {
        RoomStore.ClaimedWindow claimed = store
                .claimAdjustment(eventId, properties.adjustInterval(), properties.healthWindow()).orElse(null);
        if (claimed == null || claimed.window().samples() == 0) {
            return;
        }
        OrderWindow window = claimed.window();
        Aimd.Decision decision = Aimd.next(room.rate(), room.adaptive(), window, properties.rateStep(),
                properties.minSamples());
        if (!store.recordAdjustment(eventId, room.rate(), decision, window, claimed.startMs())
                || decision.direction() == Aimd.Direction.KEEP) {
            return;
        }
        String direction = decision.direction().name().toLowerCase(Locale.ROOT);
        metrics.rate(eventId, decision.rate());
        metrics.rateChanged(eventId, direction);
        log.info("Waiting room rate of event {} went {} from {} to {} per second: p95 {} ms, error share {}, {} orders",
                eventId, direction, room.rate(), decision.rate(), window.p95Ms(),
                String.format(Locale.ROOT, "%.3f", window.errorShare()), window.samples());
    }
}
