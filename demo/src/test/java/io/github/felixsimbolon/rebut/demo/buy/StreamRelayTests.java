package io.github.felixsimbolon.rebut.demo.buy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import io.github.felixsimbolon.rebut.demo.DemoProperties;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

class StreamRelayTests {

    private static final Duration SOON = Duration.ofSeconds(10);
    private static final Buyer BUYER = new Buyer("user-1", () -> "token-1");
    private static final UUID ORDER = UUID.randomUUID();

    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> lastEventId = new AtomicReference<>();
    private final CountDownLatch more = new CountDownLatch(1);
    private HttpServer gateway;
    private StreamRelay relay;

    @BeforeEach
    void startGateway() throws IOException {
        gateway = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        gateway.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        gateway.start();
        relay = new StreamRelay(new DemoProperties("http://127.0.0.1:" + gateway.getAddress().getPort(), null, null,
                null, Map.of(), null, null, null, Duration.ofMinutes(10), Duration.ofSeconds(15),
                Duration.ofMillis(500), Duration.ofSeconds(20), new DemoProperties.Limits(500, 1000, 20, 60, 100),
                new DemoProperties.Defaults(200, 60, 5, true, 20, 10), 4));
    }

    @AfterEach
    void stopGateway() {
        more.countDown();
        gateway.stop(0);
    }

    @Test
    void eventsReachTheBrowserAsTheyArriveWithTheSessionsToken() throws Exception {
        gateway.createContext("/orders/" + ORDER + "/stream", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            lastEventId.set(exchange.getRequestHeaders().getFirst("Last-Event-ID"));
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write("data: first\n\n".getBytes(StandardCharsets.UTF_8));
                body.flush();
                more.await(30, TimeUnit.SECONDS);
                body.write("data: second\n\n".getBytes(StandardCharsets.UTF_8));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        MockHttpServletResponse response = new MockHttpServletResponse();

        Thread relaying = Thread.ofVirtual().start(() -> {
            try {
                relay.order(BUYER, ORDER, "3", response);
            } catch (IOException | InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });

        // The first event is through while the gateway still holds the stream open.
        await().atMost(SOON).until(() -> content(response).equals("data: first\n\n"));
        more.countDown();
        relaying.join(SOON);
        assertThat(content(response)).isEqualTo("data: first\n\ndata: second\n\n");
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo("text/event-stream");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(authorization.get()).isEqualTo("Bearer token-1");
        assertThat(lastEventId.get()).isEqualTo("3");
    }

    @Test
    void aRefusedStreamKeepsItsStatusAndRetryAfter() throws Exception {
        gateway.createContext("/orders/" + ORDER + "/stream", exchange -> {
            byte[] body = "{\"status\":503}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/problem+json");
            exchange.getResponseHeaders().add("Retry-After", "5");
            exchange.sendResponseHeaders(503, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        MockHttpServletResponse response = new MockHttpServletResponse();

        relay.order(BUYER, ORDER, null, response);

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeader("Retry-After")).isEqualTo("5");
        assertThat(response.getContentAsString()).isEqualTo("{\"status\":503}");
    }

    @Test
    void theQueueStreamIsTheGatewaysStreamOfTheBuyersOwnPlace() throws Exception {
        UUID event = UUID.randomUUID();
        gateway.createContext("/events/" + event + "/queue/me/stream", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = "data: place\n\n".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        MockHttpServletResponse response = new MockHttpServletResponse();

        relay.queue(BUYER, event, null, response);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(content(response)).isEqualTo("data: place\n\n");
        assertThat(authorization.get()).isEqualTo("Bearer token-1");
    }

    private static String content(MockHttpServletResponse response) {
        return new String(response.getContentAsByteArray(), StandardCharsets.UTF_8);
    }
}
