package io.github.felixsimbolon.rebut.gateway.ratelimit;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/** Own filter instead of the built-in Bucket4j one, which has neither Retry-After nor fail open. */
@Component
public class RateLimitFilter {

    public static final String BUYER_HEADER = "X-Buyer-Id";
    /** Set by the gateway on every request; a client's own is overwritten. */
    public static final String CLIENT_ADDRESS_HEADER = "X-Client-Address";

    private final RateLimiter limiter;

    RateLimitFilter(RateLimiter limiter) {
        this.limiter = limiter;
    }

    /** For buyer routes: one bucket per buyer. */
    public HandlerFilterFunction<ServerResponse, ServerResponse> forBucket(BucketKind kind) {
        return (request, next) -> {
            String buyerId = request.headers().firstHeader(BUYER_HEADER);
            if (buyerId == null || buyerId.isBlank()) {
                return problem(HttpStatus.BAD_REQUEST, BUYER_HEADER + " header is required", null);
            }
            return limit(kind, buyerId, request, next);
        };
    }

    /** For public routes, where nobody has said who they are: one bucket per client address. */
    public HandlerFilterFunction<ServerResponse, ServerResponse> forClientAddress(BucketKind kind) {
        return (request, next) ->
                limit(kind, "ip:" + request.headers().firstHeader(CLIENT_ADDRESS_HEADER), request, next);
    }

    /**
     * For a public read a buyer may also make with a token: the buyer's own bucket then, the client address's if not.
     * The identity filter removes a client's own X-Buyer-Id first, so a caller cannot choose which bucket is charged.
     */
    public HandlerFilterFunction<ServerResponse, ServerResponse> forBuyerOrAddress(BucketKind kind) {
        return (request, next) -> {
            String buyerId = request.headers().firstHeader(BUYER_HEADER);
            String caller = buyerId != null ? buyerId : "ip:" + request.headers().firstHeader(CLIENT_ADDRESS_HEADER);
            return limit(kind, caller, request, next);
        };
    }

    private ServerResponse limit(BucketKind kind, String key, ServerRequest request,
            HandlerFunction<ServerResponse> next) throws Exception {
        RateLimiter.Decision decision = limiter.check(kind, key);
        if (!decision.allowed()) {
            return problem(HttpStatus.TOO_MANY_REQUESTS, "Too many requests, retry later",
                    decision.retryAfterSeconds());
        }
        return next.handle(request);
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
