package io.github.felixsimbolon.rebut.gateway;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

/**
 * The body of a service's answer is copied after the route's filters have returned, so {@link UpstreamErrors} never
 * sees a failure there. The JDK client's read timeout also covers that copy: an answer whose headers came in time
 * but whose body did not is cut off with "closed". This turns such a failure into 504 when the timeout cut it off
 * and 502 when the service broke the connection, as long as nothing has been sent to the buyer yet. Nothing is retried.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class UpstreamBodyErrors implements HandlerExceptionResolver {

    private static final Logger log = LoggerFactory.getLogger(UpstreamBodyErrors.class);

    @Override
    public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response, Object handler,
            Exception error) {
        // Part of the answer is already with the buyer, so the status cannot change; the container drops the connection.
        if (!(error instanceof IOException) || isClientGone(error) || response.isCommitted()) {
            return null;
        }
        HttpStatus status = isTimeout(error) ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.BAD_GATEWAY;
        log.debug("{} {} failed with {} while copying the answer: {}", request.getMethod(), request.getRequestURI(),
                status.value(), error.toString());
        try {
            response.reset();
            response.setStatus(status.value());
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            response.getWriter().write("{\"title\":\"" + status.getReasonPhrase() + "\",\"status\":" + status.value()
                    + ",\"detail\":\"" + (status == HttpStatus.GATEWAY_TIMEOUT
                            ? "The service did not finish its answer in time"
                            : "The service's answer was cut off") + "\"}");
        } catch (IOException | IllegalStateException e) {
            return null;
        }
        return new ModelAndView();
    }

    /** A failed write to the buyer, not a failure of the service. */
    private static boolean isClientGone(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause.getClass().getSimpleName().equals("ClientAbortException")) {
                return true;
            }
        }
        return false;
    }

    /** The JDK client reports its own timeout cutting off a body only as a cancelled subscription. */
    private static boolean isTimeout(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException
                    || "subscription cancelled".equals(cause.getMessage())) {
                return true;
            }
        }
        return false;
    }
}
