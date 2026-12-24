package io.github.felixsimbolon.rebut.gateway.waitingroom;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs in every gateway instance. All of them try each tick and Redis lets one admit per room per tick, so adding
 * instances never raises the rate and losing one does not stop the room.
 */
@Component
class Admitter {

    private static final Logger log = LoggerFactory.getLogger(Admitter.class);

    private final RoomStore store;
    private final RoomDirectory directory;
    private final SoldOutWatcher soldOut;
    private final RateAdjuster adjuster;
    private final RoomMetrics metrics;
    private final WaitingRoomProperties properties;
    private final SecureRandom random = new SecureRandom();

    Admitter(RoomStore store, RoomDirectory directory, SoldOutWatcher soldOut, RateAdjuster adjuster,
            RoomMetrics metrics, WaitingRoomProperties properties) {
        this.store = store;
        this.directory = directory;
        this.soldOut = soldOut;
        this.adjuster = adjuster;
        this.metrics = metrics;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${gateway.waiting-room.tick}", initialDelayString = "${gateway.waiting-room.tick}")
    void tick() {
        try {
            directory.replace(store.categoryMap());
            for (String eventId : store.openRooms()) {
                admitFor(eventId);
                soldOut.checkIfDue(eventId);
            }
        } catch (RoomUnavailable e) {
            // Counted and logged by the store; the next tick tries again.
        }
    }

    private void admitFor(String eventId) {
        Optional<RoomStore.RoomStatus> room = store.status(eventId);
        if (room.isEmpty()) {
            metrics.roomClosed(eventId);
            return;
        }
        metrics.rate(eventId, room.get().rate());
        String seed = LotteryDraw.newSeed(random);
        RoomStore.AdmitResult result = store.admit(eventId, freshTokens(room.get()), properties.sweepLimit(), seed);
        metrics.queueLength(eventId, result.ran() ? result.queued() : room.get().queued());
        if (result.ran()) {
            metrics.admitted(result.admitted());
            metrics.skippedAbandoned(result.skipped());
            if (result.drawn() >= 0) {
                log.info("Waiting room lottery of event {} drew {} buyers into the line with seed {}", eventId,
                        result.drawn(), seed);
            }
            if (room.get().adaptive() != null) {
                adjuster.adjustIfDue(eventId, room.get());
            }
        }
    }

    private List<String> freshTokens(RoomStore.RoomStatus room) {
        long perTick = Math.ceilDiv(room.rate() * room.tickMs(), 1000L);
        List<String> tokens = new ArrayList<>();
        for (long i = 0; i < perTick; i++) {
            byte[] bytes = new byte[16];
            random.nextBytes(bytes);
            tokens.add(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
        }
        return tokens;
    }
}
