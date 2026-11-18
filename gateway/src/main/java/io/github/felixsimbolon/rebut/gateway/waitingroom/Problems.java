package io.github.felixsimbolon.rebut.gateway.waitingroom;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.ServerResponse;

final class Problems {

    private Problems() {
    }

    static ServerResponse problem(HttpStatus status, String detail) {
        return ServerResponse.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(ProblemDetail.forStatusAndDetail(status, detail));
    }

    /** The room fails closed: with Redis away nobody can be told their place or checked for a token. */
    static HandlerFilterFunction<ServerResponse, ServerResponse> unavailableAs503(WaitingRoomProperties properties) {
        return (request, next) -> {
            try {
                return next.handle(request);
            } catch (RoomUnavailable e) {
                return ServerResponse.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .header(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, properties.retryAfter().toSeconds())))
                        .body(ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                                "The waiting room is not available, retry later"));
            }
        };
    }
}
