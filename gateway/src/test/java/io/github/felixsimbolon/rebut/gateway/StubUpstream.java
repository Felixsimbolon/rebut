package io.github.felixsimbolon.rebut.gateway;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** A tiny upstream that records what it receives. With {@code neverAnswers} it accepts requests and says nothing. */
final class StubUpstream implements AutoCloseable {

    record Received(String method, String path, Map<String, String> headers, String body) {
    }

    private final String name;
    private final HttpServer server;
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private final Map<String, Canned> canned = new ConcurrentHashMap<>();

    private record Canned(int status, String body) {
    }

    StubUpstream(String name, boolean neverAnswers) {
        this.name = name;
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            if (neverAnswers) {
                record(exchange);
                try {
                    TimeUnit.MINUTES.sleep(1);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                exchange.close();
                return;
            }
            answer(exchange);
        });
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    List<Received> received() {
        return List.copyOf(received);
    }

    /** Answers GET and POST on exactly this path with the given status and body, ahead of the built-in answers. */
    void respondTo(String path, int status, String body) {
        canned.put(path, new Canned(status, body));
    }

    void reset() {
        received.clear();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void record(HttpExchange exchange) throws IOException {
        Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        exchange.getRequestHeaders().forEach((key, values) -> headers.put(key, values.getFirst()));
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        received.add(new Received(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath(), headers, body));
    }

    private void answer(HttpExchange exchange) throws IOException {
        record(exchange);
        String path = exchange.getRequestURI().getRawPath();
        Canned fixed = canned.get(path);
        if (fixed != null) {
            reply(exchange, fixed.status(), fixed.body());
        } else if (path.contains("/stall-after-headers/")) {
            stallAfterHeaders(exchange, 1000, 10, lastNumber(path));
        } else if (path.contains("/stall-after-20k/")) {
            stallAfterHeaders(exchange, 100_000, 20_000, lastNumber(path));
        } else if (path.contains("/slow-headers/")) {
            sleep(lastNumber(path));
            reply(exchange, 200, "{\"from\":\"" + name + "\"}");
        } else if ("POST".equals(exchange.getRequestMethod()) && path.equals("/orders")) {
            exchange.getResponseHeaders().add("Location", "/orders/stub-order");
            reply(exchange, 202, "{\"orderId\":\"stub-order\"}");
        } else {
            reply(exchange, 200, "{\"from\":\"" + name + "\"}");
        }
    }

    /** Promises a body, sends part of it and goes quiet for the given time, then drops the connection. */
    private void stallAfterHeaders(HttpExchange exchange, int promised, int sent, long millis) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, promised);
        exchange.getResponseBody().write(new byte[sent]);
        exchange.getResponseBody().flush();
        sleep(millis);
        exchange.close();
    }

    private static long lastNumber(String path) {
        return Long.parseLong(path.substring(path.lastIndexOf('/') + 1));
    }

    private static void sleep(long millis) {
        try {
            TimeUnit.MILLISECONDS.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
