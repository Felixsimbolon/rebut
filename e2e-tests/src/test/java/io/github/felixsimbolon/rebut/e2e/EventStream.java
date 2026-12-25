package io.github.felixsimbolon.rebut.e2e;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.JsonNode;

/** One open Server-Sent Events stream of a buyer through the gateway, read on its own thread. */
final class EventStream implements AutoCloseable {

    private static final JsonNode ENDED = Api.JSON.createObjectNode();

    private final InputStream body;
    private final BlockingQueue<JsonNode> events = new LinkedBlockingQueue<>();
    private final String path;

    private EventStream(String path, InputStream body) {
        this.path = path;
        this.body = body;
    }

    static EventStream open(String path, String buyerId) {
        return open(Stack.GATEWAY, path, buyerId);
    }

    /** A stream held by the gateway at {@code gatewayUrl}. */
    static EventStream open(String gatewayUrl, String path, String buyerId) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(gatewayUrl + path))
                .header("Authorization", "Bearer " + TestTokens.forBuyer(buyerId))
                .header("X-Forwarded-For", TestTokens.address(buyerId))
                .header("Accept", "text/event-stream")
                .build();
        try {
            HttpResponse<InputStream> response = Api.http().send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) {
                response.body().close();
                throw new AssertionError("GET " + path + " answered " + response.statusCode());
            }
            EventStream stream = new EventStream(path, response.body());
            Thread.ofVirtual().start(stream::read);
            return stream;
        } catch (IOException e) {
            throw new AssertionError("GET " + path + " failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted during GET " + path, e);
        }
    }

    /** The data of the next events until one has this status; fails at the deadline or when the stream ends first. */
    JsonNode awaitStatus(String status, Duration timeout) {
        long giveUp = System.nanoTime() + timeout.toNanos();
        StringBuilder seen = new StringBuilder();
        while (true) {
            JsonNode event = next(giveUp - System.nanoTime());
            if (event == null || event == ENDED) {
                throw new AssertionError(path + (event == null ? " sent no " : " ended without ") + status
                        + " within " + timeout + ", statuses seen:" + seen);
            }
            String now = event.path("status").asString();
            if (status.equals(now)) {
                return event;
            }
            seen.append(' ').append(now);
        }
    }

    /** Whether the server ends the stream within the timeout without sending anything more. */
    boolean endsWithin(Duration timeout) {
        return next(timeout.toNanos()) == ENDED;
    }

    private JsonNode next(long nanos) {
        try {
            return events.poll(Math.max(0, nanos), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while reading " + path, e);
        }
    }

    private void read() {
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
            for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                // Each event of these streams is one line of JSON; ids, names and heartbeats are not needed here.
                if (line.startsWith("data:")) {
                    events.add(Api.JSON.readTree(line.substring("data:".length())));
                }
            }
        } catch (IOException e) {
            // Closed from here or cut by the server; either way the stream is over.
        }
        events.add(ENDED);
    }

    @Override
    public void close() {
        try {
            body.close();
        } catch (IOException e) {
            throw new AssertionError("Could not close " + path, e);
        }
    }
}
