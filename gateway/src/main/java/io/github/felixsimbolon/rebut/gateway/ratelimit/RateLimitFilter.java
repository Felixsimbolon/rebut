package io.github.felixsimbolon.rebut.gateway.ratelimit;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/** Own filter instead of the built-in Bucket4j one, which has neither Retry-After nor fail open. */
@Component
public class RateLimitFilter {

    static final String BUYER_HEADER = "X-Buyer-Id";

    private final RateLimiter limiter;

    RateLimitFilter(RateLimiter limiter) {
        this.limiter = limiter;
    }

    public HandlerFilterFunction<ServerResponse, ServerResponse> forBucket(BucketKind kind) {
        return (request, next) -> {
            String buyerId = request.headers().firstHeader(BUYER_HEADER);
            if (buyerId == null || buyerId.isBlank()) {
                return problem(HttpStatus.BAD_REQUEST, BUYER_HEADER + " header is required", null);
            }
            RateLimiter.Decision decision = limiter.check(kind, buyerId);
            if (!decision.allowed()) {
                return problem(HttpStatus.TOO_MANY_REQUESTS, "Too many requests, retry later",
                        decision.retryAfterSeconds());
            }
            return next.handle(request);
        };
    }

    private static ServerResponse problem(HttpStatus status, String detail, Long retryAfterSeconds) {
        ServerResponse.BodyBuilder response = ServerResponse.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (retryAfterSeconds != null) {
            response.header(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds));
        }
        return response.body(ProblemDetail.forStatusAndDetail(status, detail));
    }
}
