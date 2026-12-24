package io.github.felixsimbolon.rebut.gateway;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Stands in for Order's {@code GET /orders/{id}}: an order is shown to its buyer only, anyone else gets 404. */
final class StubOrders implements AutoCloseable {

    private record Order(String buyerId, String status) {
    }

    private final HttpServer server;
    private final Map<String, Order> orders = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> reads = new ConcurrentHashMap<>();

    StubOrders() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::answer);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    UUID place(String buyerId, String status) {
        UUID orderId = UUID.randomUUID();
        orders.put(orderId.toString(), new Order(buyerId, status));
        return orderId;
    }

    void move(UUID orderId, String status) {
        orders.computeIfPresent(orderId.toString(), (id, order) -> new Order(order.buyerId(), status));
    }

    int reads(UUID orderId) {
        AtomicInteger count = reads.get(orderId.toString());
        return count == null ? 0 : count.get();
    }

    private void answer(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getRawPath();
        String id = path.substring(path.lastIndexOf('/') + 1);
        reads.computeIfAbsent(id, key -> new AtomicInteger()).incrementAndGet();
        Order order = orders.get(id);
        boolean theirs = order != null && order.buyerId().equals(exchange.getRequestHeaders().getFirst("X-Buyer-Id"));
        byte[] body = (theirs
                ? "{\"orderId\":\"" + id + "\",\"status\":\"" + order.status() + "\"}"
                : "{\"title\":\"Not Found\",\"status\":404}").getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", theirs ? "application/json" : "application/problem+json");
        exchange.sendResponseHeaders(theirs ? 200 : 404, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
