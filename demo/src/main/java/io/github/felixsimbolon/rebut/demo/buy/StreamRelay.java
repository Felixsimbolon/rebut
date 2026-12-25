package io.github.felixsimbolon.rebut.demo.buy;

import io.github.felixsimbolon.rebut.demo.DemoProperties;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

/**
 * Passes the gateway's event streams on to the browser, whose EventSource cannot send a bearer header: the request to
 * the gateway carries the token held for the login, and the bytes are written and flushed as they arrive. A refusal
 * (503 with Retry-After among them) goes through as it is, and the page then polls. The token is checked when the
 * stream opens, so a stream can outlive it by at most the gateway's stream lifetime.
 */
@Component
public class StreamRelay {

    /** For the answer's status and headers only; the body then runs as long as the gateway keeps it open. */
    private static final Duration ANSWER_WITHIN = Duration.ofSeconds(10);
    private static final int CHUNK = 4096;

    private final DemoProperties props;
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(3))
            .build();
    private final Set<InputStream> open = ConcurrentHashMap.newKeySet();

    public StreamRelay(DemoProperties props) {
        this.props = props;
    }

    public void order(Buyer buyer, UUID orderId, String lastEventId, HttpServletResponse response)
            throws IOException, InterruptedException {
        relay(props.gatewayUrl() + "/orders/" + orderId + "/stream", buyer, lastEventId, response);
    }

    public void queue(Buyer buyer, UUID eventId, String lastEventId, HttpServletResponse response)
            throws IOException, InterruptedException {
        relay(props.gatewayUrl() + "/events/" + eventId + "/queue/me/stream", buyer, lastEventId, response);
    }

    private void relay(String url, Buyer buyer, String lastEventId, HttpServletResponse response)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + buyer.token().value());
        if (lastEventId != null) {
            request.header("Last-Event-ID", lastEventId);
        }
        HttpResponse<InputStream> answer = send(request.GET().build());
        InputStream body = answer.body();
        open.add(body);
        try (body) {
            response.setStatus(answer.statusCode());
            answer.headers().firstValue(HttpHeaders.CONTENT_TYPE).ifPresent(response::setContentType);
            answer.headers().firstValue(HttpHeaders.RETRY_AFTER)
                    .ifPresent(wait -> response.setHeader(HttpHeaders.RETRY_AFTER, wait));
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            response.setHeader("X-Accel-Buffering", "no");
            copy(body, response);
        } finally {
            // Closing the body cancels the request, so the gateway lets go of the stream too.
            open.remove(body);
        }
    }

    private HttpResponse<InputStream> send(HttpRequest request) throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<InputStream>> answer = http.sendAsync(request, BodyHandlers.ofInputStream());
        try {
            return answer.get(ANSWER_WITHIN.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            answer.cancel(true);
            throw new IOException("The gateway did not answer in time", e);
        } catch (ExecutionException e) {
            throw new IOException("The gateway did not answer", e.getCause());
        }
    }

    /** Ends quietly when either side goes away: the browser closed its page, or the gateway cut the stream. */
    private static void copy(InputStream body, HttpServletResponse response) {
        try {
            OutputStream out = response.getOutputStream();
            byte[] chunk = new byte[CHUNK];
            response.flushBuffer();
            for (int read = body.read(chunk); read >= 0; read = body.read(chunk)) {
                out.write(chunk, 0, read);
                out.flush();
            }
        } catch (IOException e) {
            // Nothing to answer with: the status and part of the stream are already on their way.
        }
    }

    /** Relays would otherwise hold the demo's graceful shutdown for as long as their streams live. */
    @EventListener(ContextClosedEvent.class)
    void stopAll() {
        open.forEach(body -> {
            try {
                body.close();
            } catch (IOException e) {
                // Closing is all that can be done.
            }
        });
    }
}
