package io.github.felixsimbolon.rebut.gateway.stream;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/** Writes Server-Sent Events on the request's own thread, flushing each so nothing waits in a buffer. */
public final class SseWriter {

    private final OutputStream out;
    private long lastId;

    private SseWriter(OutputStream out, long lastId) {
        this.out = out;
        this.lastId = lastId;
    }

    /**
     * @param lastEventId the client's Last-Event-ID, so the ids go on from there; the client gets the current state
     *                    first either way, so nothing is replayed
     */
    public static SseWriter open(HttpServletResponse response, String lastEventId) throws IOException {
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        // nginx buffers a proxied answer unless it says not to.
        response.setHeader("X-Accel-Buffering", "no");
        return new SseWriter(response.getOutputStream(), parse(lastEventId));
    }

    /** @param data one line, for example compact JSON */
    public void event(String name, String data) throws IOException {
        write("id: " + ++lastId + "\nevent: " + name + "\ndata: " + data + "\n\n");
    }

    /** A line the client ignores. Writing it fails once the client has gone. */
    public void heartbeat() throws IOException {
        write(": keep-alive\n\n");
    }

    private void write(String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static long parse(String lastEventId) {
        if (lastEventId == null) {
            return 0;
        }
        try {
            return Math.max(0, Long.parseLong(lastEventId.trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
