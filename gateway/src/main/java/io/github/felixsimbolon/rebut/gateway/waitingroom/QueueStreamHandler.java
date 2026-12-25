package io.github.felixsimbolon.rebut.gateway.waitingroom;

import io.github.felixsimbolon.rebut.gateway.stream.Mailbox;
import io.github.felixsimbolon.rebut.gateway.stream.OpenStreams;
import io.github.felixsimbolon.rebut.gateway.stream.SseWriter;
import io.github.felixsimbolon.rebut.gateway.stream.StreamProperties;
import io.github.felixsimbolon.rebut.gateway.stream.StreamRefusals;
import io.github.felixsimbolon.rebut.gateway.stream.StreamSchedule;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code GET /events/{id}/queue/me/stream}: what {@code GET /events/{id}/queue/me} answers, now and then each time it
 * changes, until the buyer has nothing left to wait for. Joining stays a POST.
 */
@Component
class QueueStreamHandler {

    private static final int BACKLOG = 4;

    private final QueueHandler queue;
    private final RoomStore store;
    private final QueueWatchers watchers;
    private final OpenStreams streams;
    private final StreamProperties properties;
    private final WaitingRoomProperties room;
    private final JsonMapper mapper;

    QueueStreamHandler(QueueHandler queue, RoomStore store, QueueWatchers watchers, OpenStreams streams,
            StreamProperties properties, WaitingRoomProperties room, JsonMapper mapper) {
        this.queue = queue;
        this.store = store;
        this.watchers = watchers;
        this.streams = streams;
        this.properties = properties;
        this.room = room;
        this.mapper = mapper;
    }

    ServerResponse stream(ServerRequest request) {
        String eventId = EventIds.canonical(request.pathVariable("eventId"));
        String buyerId = request.headers().firstHeader(QueueHandler.BUYER_HEADER);
        ServerResponse refusal = queue.refusal(eventId, buyerId);
        if (refusal != null) {
            return refusal;
        }
        String lastEventId = request.headers().firstHeader("Last-Event-ID");
        return ServerResponse.ok().build((servletRequest, response) -> {
            serve(new RoomStore.Look(eventId, buyerId), lastEventId, response);
            return null;
        });
    }

    private void serve(RoomStore.Look look, String lastEventId, HttpServletResponse response) throws IOException {
        Mailbox<QueueHandler.View> mailbox = new Mailbox<>(BACKLOG);
        if (!streams.tryOpen(OpenStreams.Kind.QUEUE, mailbox)) {
            StreamRefusals.unavailable(response, "Too many open streams, poll the queue instead",
                    properties.retryAfter());
            return;
        }
        QueueWatchers.Watcher watcher = null;
        try {
            QueueHandler.View first;
            try {
                first = queue.answer(store.enter(look.eventId(), look.buyerId(), false));
            } catch (RoomUnavailable e) {
                StreamRefusals.unavailable(response, "The waiting room is not available, retry later",
                        room.retryAfter());
                return;
            }
            SseWriter out = SseWriter.open(response, lastEventId);
            send(first, out);
            if (waiting(first)) {
                watcher = watchers.add(look, mailbox);
                follow(first, mailbox, out);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            watchers.remove(watcher);
            streams.closed(OpenStreams.Kind.QUEUE, mailbox);
        }
    }

    private void follow(QueueHandler.View sent, Mailbox<QueueHandler.View> mailbox, SseWriter out)
            throws IOException, InterruptedException {
        // The admission tick reads the room, so there is no quiet interval after which to read it from here.
        StreamSchedule schedule = new StreamSchedule(System.nanoTime(), properties.lifetime(), properties.heartbeat(),
                properties.lifetime());
        QueueHandler.View last = sent;
        while (waiting(last) && !schedule.over(System.nanoTime())) {
            QueueHandler.View next = mailbox.await(schedule.untilNext(System.nanoTime()));
            if (mailbox.closed()) {
                return;
            }
            if (next != null && !next.equals(last)) {
                send(next, out);
                schedule.wrote(System.nanoTime());
                last = next;
            }
            if (schedule.heartbeatDue(System.nanoTime())) {
                out.heartbeat();
                schedule.wrote(System.nanoTime());
            }
        }
    }

    /** Only a buyer in the lobby or in the line has more to hear; every other status ends the stream. */
    private static boolean waiting(QueueHandler.View view) {
        return "LOBBY".equals(view.status()) || "WAITING".equals(view.status());
    }

    private void send(QueueHandler.View view, SseWriter out) throws IOException {
        out.event("queue", mapper.writeValueAsString(view));
        streams.pushed(OpenStreams.Kind.QUEUE);
    }
}
