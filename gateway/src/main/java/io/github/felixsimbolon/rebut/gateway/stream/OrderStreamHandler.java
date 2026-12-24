package io.github.felixsimbolon.rebut.gateway.stream;

import io.github.felixsimbolon.rebut.gateway.ratelimit.RateLimitFilter;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code GET /orders/{id}/stream}: the order's status now, then every change, until it reaches its end or the stream
 * its lifetime. The request's own virtual thread waits and writes.
 */
@Component
class OrderStreamHandler {

    private static final int BACKLOG = 32;

    private record Status(UUID orderId, String status) {
    }

    private final OrderReader reader;
    private final OrderHub hub;
    private final OpenStreams streams;
    private final StreamProperties properties;
    private final JsonMapper mapper;

    OrderStreamHandler(OrderReader reader, OrderHub hub, OpenStreams streams, StreamProperties properties,
            JsonMapper mapper) {
        this.reader = reader;
        this.hub = hub;
        this.streams = streams;
        this.properties = properties;
        this.mapper = mapper;
    }

    ServerResponse stream(ServerRequest request) {
        UUID orderId;
        try {
            orderId = UUID.fromString(request.pathVariable("orderId"));
        } catch (IllegalArgumentException e) {
            return ServerResponse.status(HttpStatus.BAD_REQUEST)
                    .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "The order id is not a valid id"));
        }
        String buyerId = request.headers().firstHeader(RateLimitFilter.BUYER_HEADER);
        String lastEventId = request.headers().firstHeader("Last-Event-ID");
        return ServerResponse.ok().build((servletRequest, response) -> {
            serve(orderId, buyerId, lastEventId, response);
            return null;
        });
    }

    private void serve(UUID orderId, String buyerId, String lastEventId, HttpServletResponse response)
            throws IOException {
        Mailbox<String> mailbox = new Mailbox<>(BACKLOG);
        if (!streams.tryOpen(OpenStreams.Kind.ORDER, mailbox)) {
            StreamRefusals.unavailable(response, "Too many open streams, poll the order instead",
                    properties.retryAfter());
            return;
        }
        try {
            // Followed before the first read, so a change made during the read is not missed.
            hub.add(orderId, mailbox);
            OrderReader.Reply first = reader.read(orderId, buyerId);
            if (first.httpStatus() >= 400 && first.httpStatus() < 500) {
                StreamRefusals.relay(response, first.httpStatus(), first.body());
                return;
            }
            if (first.httpStatus() != 200) {
                StreamRefusals.unavailable(response, "The order cannot be read right now", properties.retryAfter());
                return;
            }
            follow(orderId, buyerId, first.status(), mailbox, SseWriter.open(response, lastEventId));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            hub.remove(orderId, mailbox);
            streams.closed(OpenStreams.Kind.ORDER, mailbox);
        }
    }

    private void follow(UUID orderId, String buyerId, String current, Mailbox<String> mailbox, SseWriter out)
            throws IOException, InterruptedException {
        OrderProgress progress = new OrderProgress();
        StreamSchedule schedule = new StreamSchedule(System.nanoTime(), properties.lifetime(), properties.heartbeat(),
                properties.quietReread());
        send(orderId, current, progress, schedule, out);
        while (!progress.finished() && !schedule.over(System.nanoTime())) {
            String pushed = mailbox.await(schedule.untilNext(System.nanoTime()));
            if (mailbox.closed()) {
                return;
            }
            boolean readAgain = schedule.quietDue(System.nanoTime());
            if (pushed != null) {
                schedule.heard(System.nanoTime());
                if (!OrderProgress.known(pushed)) {
                    readAgain = true;
                } else if (progress.pushedIsNews(pushed)) {
                    send(orderId, pushed, progress, schedule, out);
                }
            }
            if (readAgain && !progress.finished()) {
                OrderReader.Reply reply = reader.read(orderId, buyerId);
                schedule.heard(System.nanoTime());
                if (reply.httpStatus() == 404) {
                    return;
                }
                if (reply.httpStatus() == 200 && progress.readIsNews(reply.status())) {
                    send(orderId, reply.status(), progress, schedule, out);
                }
            }
            if (schedule.heartbeatDue(System.nanoTime())) {
                out.heartbeat();
                schedule.wrote(System.nanoTime());
            }
        }
    }

    private void send(UUID orderId, String status, OrderProgress progress, StreamSchedule schedule, SseWriter out)
            throws IOException {
        out.event("status", mapper.writeValueAsString(new Status(orderId, status)));
        progress.sent(status);
        schedule.wrote(System.nanoTime());
        streams.pushed(OpenStreams.Kind.ORDER);
    }
}
