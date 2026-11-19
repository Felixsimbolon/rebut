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
     * @param status                 WAITING, ADMITTED, SOLD_OUT, NOT_IN_QUEUE or CLOSED (no room: orders need no token)
     * @param position               1 for the next buyer to be let in; exact, only while WAITING
     * @param estimatedWaitSeconds   a guess from position and the admission rate, not a promise
     * @param pollAfterSeconds       when to ask again; asking is also what keeps the place
     * @param admissionToken         sent as X-Admission-Token on POST /orders; only when ADMITTED
     * @param tokenExpiresAt         after this the token stops working and the place is lost
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record View(String status, Long position, Long estimatedWaitSeconds, Long pollAfterSeconds, String admissionToken,
            Instant tokenExpiresAt) {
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
            case WAITING -> {
                long perSecond = Math.max(1, entry.rate());
                long estimate = Math.ceilDiv(entry.position(), perSecond);
                yield new View("WAITING", entry.position(), estimate, pollAfter(estimate, entry.abandonMs()), null, null);
            }
            case ADMITTED -> new View("ADMITTED", null, null, null, entry.token(),
                    Instant.ofEpochMilli(entry.expiresAtMs()));
            default -> new View(entry.state().name(), null, null, null, null, null);
        };
    }

    /** Polls far enough apart to stay cheap, and well inside the abandon timeout so a slow poll does not cost the place. */
    private long pollAfter(long estimateSeconds, long abandonMs) {
        long ceiling = Math.max(1, Math.min(properties.maxPollSeconds(), abandonMs / 3000));
        return Math.min(ceiling, Math.max(1, Math.ceilDiv(estimateSeconds, 4)));
    }

}
