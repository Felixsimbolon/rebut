package io.github.felixsimbolon.rebut.gateway.waitingroom;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/** The buyer-facing queue endpoints, answered by the gateway itself and never forwarded. */
@Component
class QueueHandler {

    static final String BUYER_HEADER = "X-Buyer-Id";
    private static final int MAX_BUYER_ID_LENGTH = 128;

    /**
     * @param status                 LOBBY (waiting for the draw, no place yet), WAITING, ADMITTED, SOLD_OUT,
     *                               NOT_IN_QUEUE or CLOSED (no room: orders need no token)
     * @param position               1 for the next buyer to be let in; exact, only while WAITING
     * @param estimatedWaitSeconds   a guess from position and the admission rate, not a promise
     * @param pollAfterSeconds       when to ask again; asking is also what keeps the place
     * @param admissionToken         sent as X-Admission-Token on POST /orders; only when ADMITTED
     * @param tokenExpiresAt         after this the token stops working and the place is lost
     * @param opensAt                when the lobby is drawn into a line; only in LOBBY
     * @param drawCommitment         SHA-256 of the draw's seed, in LOBBY and in every answer after the draw
     * @param drawSeed               the seed, only after the draw, as are lobbySize and drawnAt
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record View(String status, Long position, Long estimatedWaitSeconds, Long pollAfterSeconds, String admissionToken,
            Instant tokenExpiresAt, Instant opensAt, String drawCommitment, String drawSeed, Long lobbySize,
            Instant drawnAt) {

        private static View of(String status, Long position, Long estimatedWaitSeconds, Long pollAfterSeconds,
                String admissionToken, Instant tokenExpiresAt, Instant opensAt) {
            return new View(status, position, estimatedWaitSeconds, pollAfterSeconds, admissionToken, tokenExpiresAt,
                    opensAt, null, null, null, null);
        }

        private View with(RoomStore.Draw draw) {
            if (draw == null) {
                return this;
            }
            boolean drawn = draw.seed() != null;
            return new View(status, position, estimatedWaitSeconds, pollAfterSeconds, admissionToken, tokenExpiresAt,
                    opensAt, draw.commitment(), draw.seed(), drawn ? draw.lobbySize() : null,
                    drawn ? Instant.ofEpochMilli(draw.drawnAtMs()) : null);
        }
    }

    /**
     * The public record of a lottery, enough to redo it: hash the seed to compare it with the commitment, then
     * shuffle the sorted buyer hashes with it.
     *
     * @param lobby the drawn buyers, first place first; left out before the draw, as are the seed and what follows it
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record DrawView(boolean drawn, Instant opensAt, String drawCommitment, String drawSeed, Long lobbySize,
            Instant drawnAt, List<Place> lobby) {
    }

    /** @param you this is the buyer id the request was sent with */
    record Place(String buyerHash, boolean you) {
    }

    private final RoomStore store;
    private final RoomMetrics metrics;
    private final WaitingRoomProperties properties;

    QueueHandler(RoomStore store, RoomMetrics metrics, WaitingRoomProperties properties) {
        this.store = store;
        this.metrics = metrics;
        this.properties = properties;
    }

    ServerResponse join(ServerRequest request) {
        return enter(request, true);
    }

    ServerResponse me(ServerRequest request) {
        return enter(request, false);
    }

    private ServerResponse enter(ServerRequest request, boolean join) {
        String eventId = EventIds.canonical(request.pathVariable("eventId"));
        String buyerId = request.headers().firstHeader(BUYER_HEADER);
        ServerResponse refusal = refusal(eventId, buyerId);
        if (refusal != null) {
            return refusal;
        }
        return ServerResponse.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(answer(store.enter(eventId, buyerId, join)));
    }

    /** Null when the request names an event and a buyer; else the 400 to send. */
    ServerResponse refusal(String eventId, String buyerId) {
        if (eventId == null) {
            return Problems.problem(HttpStatus.BAD_REQUEST, "The event id is not a valid id");
        }
        if (buyerId == null || buyerId.isBlank() || buyerId.length() > MAX_BUYER_ID_LENGTH) {
            return Problems.problem(HttpStatus.BAD_REQUEST,
                    BUYER_HEADER + " header is required and at most " + MAX_BUYER_ID_LENGTH + " characters");
        }
        return null;
    }

    /** What the buyer is told for an entry, counted once, whether it goes out as a poll's answer or on a stream. */
    View answer(RoomStore.Entry entry) {
        if (entry.joined()) {
            metrics.joined();
        }
        if (entry.first() && entry.state() == RoomStore.State.ADMITTED) {
            metrics.admittedSeen();
        } else if (entry.first() && entry.state() == RoomStore.State.SOLD_OUT) {
            metrics.soldOutRemoved();
        }
        return view(entry).with(entry.draw());
    }

    ServerResponse draw(ServerRequest request) {
        String eventId = EventIds.canonical(request.pathVariable("eventId"));
        if (eventId == null) {
            return Problems.problem(HttpStatus.BAD_REQUEST, "The event id is not a valid id");
        }
        RoomStore.PublicDraw record = store.draw(eventId).orElse(null);
        if (record == null) {
            return Problems.problem(HttpStatus.NOT_FOUND, "This event has no lottery");
        }
        // Anyone may read the draw; a buyer id, there only when a token gave one, marks the caller's own entry.
        String buyerId = request.headers().firstHeader(BUYER_HEADER);
        String own = buyerId == null ? null : LotteryDraw.sha256(buyerId);
        RoomStore.Draw draw = record.draw();
        boolean drawn = draw.seed() != null;
        return ServerResponse.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(new DrawView(drawn, Instant.ofEpochMilli(record.opensAtMs()), draw.commitment(), draw.seed(),
                        drawn ? draw.lobbySize() : null, drawn ? Instant.ofEpochMilli(draw.drawnAtMs()) : null,
                        drawn ? record.order().stream().map(hash -> new Place(hash, hash.equals(own))).toList()
                                : null));
    }

    private View view(RoomStore.Entry entry) {
        return switch (entry.state()) {
            case LOBBY -> View.of("LOBBY", null, null,
                    pollAfter(Math.ceilDiv(Math.max(0, entry.msUntilOpen()), 1000), properties.maxPollSeconds(),
                            entry.abandonMs()),
                    null, null, Instant.ofEpochMilli(entry.opensAtMs()));
            case WAITING -> {
                long perSecond = Math.max(1, entry.rate());
                long estimate = Math.ceilDiv(entry.position(), perSecond);
                yield View.of("WAITING", entry.position(), estimate,
                        pollAfter(estimate, Math.ceilDiv(estimate, 4), entry.abandonMs()), null, null, null);
            }
            case ADMITTED -> View.of("ADMITTED", null, null, null, entry.token(),
                    Instant.ofEpochMilli(entry.expiresAtMs()), null);
            default -> View.of(entry.state().name(), null, null, null, null, null, null);
        };
    }

    /**
     * Polls far enough apart to stay cheap, and well inside the abandon timeout so a slow poll does not cost the place.
     *
     * @param seconds what is left to wait; no poll is asked to sleep past it
     * @param wanted  the interval to ask for when the other limits allow it
     */
    private long pollAfter(long seconds, long wanted, long abandonMs) {
        long ceiling = Math.max(1, Math.min(properties.maxPollSeconds(), abandonMs / 3000));
        return Math.max(1, Math.min(ceiling, Math.min(wanted, seconds)));
    }

}
