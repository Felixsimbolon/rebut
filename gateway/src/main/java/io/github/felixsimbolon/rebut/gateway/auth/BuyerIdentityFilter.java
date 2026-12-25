package io.github.felixsimbolon.rebut.gateway.auth;

import io.github.felixsimbolon.rebut.gateway.ratelimit.RateLimitFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.RequestPath;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import tools.jackson.databind.json.JsonMapper;

/**
 * Decides who a request is from before routing, rate limiting and the waiting room see it. X-Buyer-Id is what the
 * services trust, so a client's own is removed from every request and only a verified token puts one back. A path
 * this filter failed to recognise as a buyer route would therefore arrive without a buyer id and be refused.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
class BuyerIdentityFilter extends OncePerRequestFilter {

    // The same parser as the routes use, so the two agree on what a path is.
    private static final PathPattern ORDERS = pattern("/orders/**");
    private static final PathPattern TICKETS = pattern("/tickets/**");
    private static final PathPattern LISTINGS = pattern("/listings/**");
    private static final PathPattern RESALES = pattern("/resales/**");
    private static final PathPattern QUEUE = pattern("/events/{eventId}/queue");
    private static final PathPattern QUEUE_ME = pattern("/events/{eventId}/queue/me");
    private static final PathPattern QUEUE_ME_STREAM = pattern("/events/{eventId}/queue/me/stream");
    private static final PathPattern DRAW = pattern("/events/{eventId}/queue/draw");

    private final TokenVerifier tokens;
    private final ClientAddresses addresses;
    private final AuthProperties properties;
    private final JsonMapper mapper;

    BuyerIdentityFilter(TokenVerifier tokens, ClientAddresses addresses, AuthProperties properties,
            JsonMapper mapper) {
        this.tokens = tokens;
        this.addresses = addresses;
        this.properties = properties;
        this.mapper = mapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        headers.put(RateLimitFilter.BUYER_HEADER, null);
        headers.put(RateLimitFilter.CLIENT_ADDRESS_HEADER, addresses.of(request));
        PathContainer path = RequestPath.parse(request.getRequestURI(), request.getContextPath())
                .pathWithinApplication();
        if (isBuyerRoute(request.getMethod(), path)) {
            String token = bearerToken(request);
            if (token == null) {
                refuse(response, HttpStatus.UNAUTHORIZED, "A bearer token is required", "Bearer");
                return;
            }
            try {
                headers.put(RateLimitFilter.BUYER_HEADER, tokens.subject(token));
            } catch (TokenVerifier.InvalidToken e) {
                refuse(response, HttpStatus.UNAUTHORIZED, "The token is not valid or has expired",
                        "Bearer error=\"invalid_token\"");
                return;
            } catch (IssuerKeys.Unavailable e) {
                response.setHeader(HttpHeaders.RETRY_AFTER,
                        Long.toString(Math.max(1, properties.jwksMinRefetchInterval().toSeconds())));
                refuse(response, HttpStatus.SERVICE_UNAVAILABLE, "Tokens cannot be checked right now", null);
                return;
            }
            // The services go by X-Buyer-Id, so the token stops here.
            headers.put(HttpHeaders.AUTHORIZATION, null);
        } else if (HttpMethod.GET.matches(request.getMethod()) && DRAW.matches(path)) {
            headers.put(RateLimitFilter.BUYER_HEADER, subjectIfValid(bearerToken(request)));
            headers.put(HttpHeaders.AUTHORIZATION, null);
        }
        chain.doFilter(new RewrittenHeaders(request, headers), response);
    }

    private static boolean isBuyerRoute(String method, PathContainer path) {
        return ORDERS.matches(path) || TICKETS.matches(path) || LISTINGS.matches(path) || RESALES.matches(path)
                || HttpMethod.POST.matches(method) && QUEUE.matches(path)
                || HttpMethod.GET.matches(method) && (QUEUE_ME.matches(path) || QUEUE_ME_STREAM.matches(path));
    }

    /** For a public read: a missing or unusable token means the caller is nobody in particular, not a refusal. */
    private String subjectIfValid(String token) {
        if (token == null) {
            return null;
        }
        try {
            return tokens.subject(token);
        } catch (TokenVerifier.InvalidToken | IssuerKeys.Unavailable e) {
            return null;
        }
    }

    private static String bearerToken(HttpServletRequest request) {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = authorization.substring(7).trim();
        return token.isEmpty() ? null : token;
    }

    private void refuse(HttpServletResponse response, HttpStatus status, String detail, String challenge)
            throws IOException {
        response.setStatus(status.value());
        if (challenge != null) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, challenge);
        }
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        Map<String, Object> problem = new LinkedHashMap<>();
        problem.put("title", status.getReasonPhrase());
        problem.put("status", status.value());
        problem.put("detail", detail);
        response.getOutputStream().write(mapper.writeValueAsBytes(problem));
    }

    private static PathPattern pattern(String path) {
        return PathPatternParser.defaultInstance.parse(path);
    }

    /** The request with some headers replaced; a null value removes the header. */
    private static final class RewrittenHeaders extends HttpServletRequestWrapper {

        private final Map<String, String> replaced;

        private RewrittenHeaders(HttpServletRequest request, Map<String, String> replaced) {
            super(request);
            this.replaced = replaced;
        }

        @Override
        public String getHeader(String name) {
            return replaced.containsKey(name) ? replaced.get(name) : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            if (!replaced.containsKey(name)) {
                return super.getHeaders(name);
            }
            String value = replaced.get(name);
            return Collections.enumeration(value == null ? List.of() : List.of(value));
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            List<String> names = new ArrayList<>(Collections.list(super.getHeaderNames()));
            names.removeIf(replaced::containsKey);
            replaced.forEach((name, value) -> {
                if (value != null) {
                    names.add(name);
                }
            });
            return Collections.enumeration(names);
        }
    }
}
