package io.github.felixsimbolon.rebut.gateway;

import java.net.SocketTimeoutException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Turns a failed call to a service into 503 when it could not be reached and 504 when it did not answer in time.
 * Nothing is retried here: a repeated POST could place an order twice.
 */
final class UpstreamErrors {

    private static final Logger log = LoggerFactory.getLogger(UpstreamErrors.class);

    private UpstreamErrors() {
    }

    static HandlerFilterFunction<ServerResponse, ServerResponse> filter() {
        return (request, next) -> {
            try {
                return next.handle(request);
            } catch (ResourceAccessException e) {
                HttpStatus status = isResponseTimeout(e) ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.SERVICE_UNAVAILABLE;
                log.debug("{} {} failed with {}: {}", request.method(), request.path(), status.value(),
                        e.getMostSpecificCause().toString());
                return ServerResponse.status(status)
                        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .body(ProblemDetail.forStatusAndDetail(status, status == HttpStatus.GATEWAY_TIMEOUT
                                ? "The service did not answer in time"
                                : "The service is not reachable"));
            }
        };
    }

    /** A connect timeout means the service could not be reached, so it stays a 503. */
    private static boolean isResponseTimeout(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpConnectTimeoutException) {
                return false;
            }
            if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }
}
