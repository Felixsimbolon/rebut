package io.github.felixsimbolon.rebut.gateway.waitingroom;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/** The two buyer-facing queue endpoints, answered by the gateway itself and never forwarded. */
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
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record View(String status, Long position, Long estimatedWaitSeconds, Long pollAfterSeconds, String admissionToken,
            Instant tokenExpiresAt, Instant opensAt) {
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
        if (eventId == null) {
            return Problems.problem(HttpStatus.BAD_REQUEST, "The event id is not a valid id");
        }
        String buyerId = request.headers().firstHeader(BUYER_HEADER);
        if (buyerId == null || buyerId.isBlank() || buyerId.length() > MAX_BUYER_ID_LENGTH) {
            return Problems.problem(HttpStatus.BAD_REQUEST,
                    BUYER_HEADER + " header is required and at most " + MAX_BUYER_ID_LENGTH + " characters");
        }
        RoomStore.Entry entry = store.enter(eventId, buyerId, join);
        if (entry.joined()) {
            metrics.joined();
        }
        if (entry.first() && entry.state() == RoomStore.State.ADMITTED) {
            metrics.admittedSeen();
        } else if (entry.first() && entry.state() == RoomStore.State.SOLD_OUT) {
            metrics.soldOutRemoved();
        }
        return ServerResponse.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(view(entry));
    }

    private View view(RoomStore.Entry entry) {
        return switch (entry.state()) {
            case LOBBY -> new View("LOBBY", null, null,
                    pollAfter(Math.ceilDiv(Math.max(0, entry.msUntilOpen()), 1000), properties.maxPollSeconds(),
                            entry.abandonMs()),
                    null, null, Instant.ofEpochMilli(entry.opensAtMs()));
            case WAITING -> {
                long perSecond = Math.max(1, entry.rate());
                long estimate = Math.ceilDiv(entry.position(), perSecond);
                yield new View("WAITING", entry.position(), estimate,
                        pollAfter(estimate, Math.ceilDiv(estimate, 4), entry.abandonMs()), null, null, null);
            }
            case ADMITTED -> new View("ADMITTED", null, null, null, entry.token(),
                    Instant.ofEpochMilli(entry.expiresAtMs()), null);
            default -> new View(entry.state().name(), null, null, null, null, null, null);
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
