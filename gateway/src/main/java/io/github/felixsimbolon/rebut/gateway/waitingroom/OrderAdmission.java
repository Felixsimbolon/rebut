package io.github.felixsimbolon.rebut.gateway.waitingroom;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Lets a POST /orders for a roomed category through only with an admission token made for that event and buyer.
 * A refused order is never forwarded. Pay and the GET routes do not use this filter.
 */
@Component
public class OrderAdmission {

    static final String TOKEN_HEADER = "X-Admission-Token";

    private final RoomStore store;
    private final RoomMetrics metrics;
    private final WaitingRoomProperties properties;

    OrderAdmission(RoomStore store, RoomMetrics metrics, WaitingRoomProperties properties) {
        this.store = store;
        this.metrics = metrics;
        this.properties = properties;
    }

    /** Fails closed: with Redis away a roomed order gets a 503, because nobody can say whether the token is good. */
    public HandlerFilterFunction<ServerResponse, ServerResponse> requireToken() {
        HandlerFilterFunction<ServerResponse, ServerResponse> unavailable = Problems.unavailableAs503(properties);
        HandlerFilterFunction<ServerResponse, ServerResponse> check = (request, next) -> {
            Object event = request.servletRequest().getAttribute(OrderRoomResolver.EVENT_ATTRIBUTE);
            if (event == null) {
                return next.handle(request);
            }
            String buyerId = request.headers().firstHeader(QueueHandler.BUYER_HEADER);
            String token = request.headers().firstHeader(TOKEN_HEADER);
            RoomStore.TokenCheck result = store.checkToken((String) event, buyerId, token == null ? "" : token);
            return switch (result) {
                case ROOM_CLOSED, VALID -> next.handle(request);
                case MISSING -> {
                    metrics.tokenRejected("missing");
                    yield Problems.problem(HttpStatus.FORBIDDEN, "This event has a waiting room; join the queue and "
                            + "send the admission token in the " + TOKEN_HEADER + " header");
                }
                case INVALID -> {
                    metrics.tokenRejected("invalid");
                    yield Problems.problem(HttpStatus.FORBIDDEN,
                            "The admission token is not valid for this buyer, or has expired");
                }
            };
        };
        return (request, next) -> unavailable.filter(request, req -> check.filter(req, next));
    }
}
