package io.github.felixsimbolon.rebut.payment;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A small HTTP server that behaves like fake-bank, so Payment talks to a real bank over real HTTP.
 * The fake-bank module cannot be used as a library (its jar is a repackaged Boot application and its
 * classes are package private), and it is not ours to change, so the same API is mimicked here, plus
 * switches for the failures the tests need: a silent bank, a bank that lost the charge, a dead bank.
 */
public final class StubBank implements AutoCloseable {

    /** What the bank does with a charge request. */
    public enum Behaviour {
        NORMAL,
        /** Every charge, repeats included, answers 503. */
        DOWN,
        /** Records the charge, then never answers within the client's timeout. Repeats hang too. */
        HANGS_AFTER_RECORDING,
        /** Never records the charge and never answers within the client's timeout. */
        HANGS_WITHOUT_RECORDING
    }

    private record Stored(String status, long amount) {
    }

    /** A payout the bank has made. */
    public record Payout(long amount, String payee) {
    }

    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpServer server;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<String, Stored> charges = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> chargePosts = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> lookups = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> refundPosts = new ConcurrentHashMap<>();
    private final AtomicInteger allChargePosts = new AtomicInteger();
    private final Map<String, Payout> payouts = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> payoutPosts = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> payoutsMade = new ConcurrentHashMap<>();

    private volatile Behaviour behaviour = Behaviour.NORMAL;
    private volatile boolean refundsDown;
    private volatile boolean lookupsDown;
    private volatile boolean payoutsDown;
    private volatile boolean payoutReplyLost;
    private volatile Duration slowDelay = Duration.ofMillis(1500);
    private final Duration hang = Duration.ofSeconds(4);

    public StubBank() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(executor);
        server.createContext("/charges", this::handle);
        server.createContext("/payouts", this::handlePayout);
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void reset() {
        behaviour = Behaviour.NORMAL;
        refundsDown = false;
        lookupsDown = false;
        slowDelay = Duration.ofMillis(1500);
        charges.clear();
        chargePosts.clear();
        lookups.clear();
        refundPosts.clear();
        allChargePosts.set(0);
        payoutsDown = false;
        payoutReplyLost = false;
        payouts.clear();
        payoutPosts.clear();
        payoutsMade.clear();
    }

    /** Every payout call, lookups included, answers 503. */
    public void payoutsDown(boolean down) {
        this.payoutsDown = down;
    }

    /** The bank pays but its answer to the payout never arrives, so only a lookup can tell. */
    public void losePayoutReply(boolean lose) {
        this.payoutReplyLost = lose;
    }

    public Optional<Payout> payout(UUID purchaseId) {
        return Optional.ofNullable(payouts.get(purchaseId.toString()));
    }

    public int payoutRequests(UUID purchaseId) {
        return count(payoutPosts, purchaseId);
    }

    /** How many times money left for this key: more than 1 would mean the seller was paid twice. */
    public int payoutsMade(UUID purchaseId) {
        return count(payoutsMade, purchaseId);
    }

    public void behave(Behaviour behaviour) {
        this.behaviour = behaviour;
    }

    public void refundsDown(boolean down) {
        this.refundsDown = down;
    }

    public void lookupsDown(boolean down) {
        this.lookupsDown = down;
    }

    public void slowDelay(Duration delay) {
        this.slowDelay = delay;
    }

    /** A charge the bank holds although Payment never heard back, as after a lost reply. */
    public void preload(UUID orderId, String status, long amount) {
        charges.put(orderId.toString(), new Stored(status, amount));
    }

    public Optional<String> statusOf(UUID orderId) {
        return Optional.ofNullable(charges.get(orderId.toString())).map(Stored::status);
    }

    public int chargeRequests(UUID orderId) {
        return count(chargePosts, orderId);
    }

    public int allChargeRequests() {
        return allChargePosts.get();
    }

    public int lookupRequests(UUID orderId) {
        return count(lookups, orderId);
    }

    public int refundRequests(UUID orderId) {
        return count(refundPosts, orderId);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String[] path = exchange.getRequestURI().getPath().split("/");
            String method = exchange.getRequestMethod();
            if (path.length == 2 && method.equals("POST")) {
                charge(exchange);
            } else if (path.length == 3 && method.equals("GET")) {
                lookup(exchange, path[2]);
            } else if (path.length == 4 && path[3].equals("refund") && method.equals("POST")) {
                refund(exchange, path[2]);
            } else {
                reply(exchange, 404, "{}");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void handlePayout(HttpExchange exchange) throws IOException {
        try (exchange) {
            String[] path = exchange.getRequestURI().getPath().split("/");
            if (payoutsDown) {
                reply(exchange, 503, "{}");
            } else if (path.length == 2 && exchange.getRequestMethod().equals("POST")) {
                JsonNode request = json.readTree(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                String key = request.get("idempotencyKey").asString();
                count(payoutPosts, key).incrementAndGet();
                Payout payout = new Payout(request.get("amount").asLong(), request.get("payee").asString());
                boolean first = payouts.putIfAbsent(key, payout) == null;
                if (first) {
                    count(payoutsMade, key).incrementAndGet();
                }
                if (payoutReplyLost) {
                    hangThenTimeOut(exchange);
                } else {
                    reply(exchange, first ? 201 : 200, "{\"status\":\"PAID\"}");
                }
            } else if (path.length == 3 && exchange.getRequestMethod().equals("GET")) {
                reply(exchange, payouts.containsKey(path[2]) ? 200 : 404, "{\"status\":\"PAID\"}");
            } else {
                reply(exchange, 404, "{}");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void charge(HttpExchange exchange) throws IOException, InterruptedException {
        JsonNode request = json.readTree(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String key = request.get("idempotencyKey").asString();
        long amount = request.get("amount").asLong();
        String token = request.get("paymentMethod").asString();
        count(chargePosts, key).incrementAndGet();
        allChargePosts.incrementAndGet();

        if (behaviour == Behaviour.DOWN) {
            reply(exchange, 503, "{}");
            return;
        }
        Stored existing = charges.get(key);
        if (behaviour == Behaviour.HANGS_WITHOUT_RECORDING) {
            hangThenTimeOut(exchange);
            return;
        }
        if (behaviour == Behaviour.HANGS_AFTER_RECORDING) {
            charges.putIfAbsent(key, new Stored("CHARGED", amount));
            hangThenTimeOut(exchange);
            return;
        }
        if (existing != null) {
            if (existing.amount() != amount) {
                reply(exchange, 409, "{}");
            } else {
                reply(exchange, existing.status().equals("DECLINED") ? 402 : 200, body(key, existing));
            }
            return;
        }
        switch (token) {
            case "tok_ok" -> {
                Stored charged = new Stored("CHARGED", amount);
                charges.put(key, charged);
                reply(exchange, 201, body(key, charged));
            }
            case "tok_decline" -> {
                Stored declined = new Stored("DECLINED", amount);
                charges.put(key, declined);
                reply(exchange, 402, body(key, declined));
            }
            case "tok_slow" -> {
                charges.put(key, new Stored("PROCESSING", amount));
                Thread.sleep(slowDelay);
                Stored charged = new Stored("CHARGED", amount);
                charges.computeIfPresent(key, (k, current) -> current.status().equals("PROCESSING") ? charged : current);
                reply(exchange, 201, body(key, charged));
            }
            case "tok_no_reply" -> {
                charges.put(key, new Stored("CHARGED", amount));
                hangThenTimeOut(exchange);
            }
            default -> reply(exchange, 400, "{}");
        }
    }

    private void lookup(HttpExchange exchange, String key) throws IOException {
        count(lookups, key).incrementAndGet();
        Stored stored = charges.get(key);
        if (behaviour == Behaviour.DOWN || lookupsDown) {
            reply(exchange, 503, "{}");
        } else if (stored == null) {
            reply(exchange, 404, "{}");
        } else {
            reply(exchange, 200, body(key, stored));
        }
    }

    private void refund(HttpExchange exchange, String key) throws IOException {
        count(refundPosts, key).incrementAndGet();
        if (behaviour == Behaviour.DOWN || refundsDown) {
            reply(exchange, 503, "{}");
            return;
        }
        Stored stored = charges.computeIfPresent(key,
                (k, current) -> current.status().equals("CHARGED") ? new Stored("REFUNDED", current.amount()) : current);
        if (stored == null) {
            reply(exchange, 404, "{}");
        } else if (stored.status().equals("REFUNDED")) {
            reply(exchange, 200, body(key, stored));
        } else {
            reply(exchange, 409, "{}");
        }
    }

    private void hangThenTimeOut(HttpExchange exchange) throws IOException, InterruptedException {
        Thread.sleep(hang);
        reply(exchange, 504, "{}");
    }

    private String body(String key, Stored stored) {
        return "{\"idempotencyKey\":\"%s\",\"status\":\"%s\",\"amount\":%d}".formatted(key, stored.status(), stored.amount());
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static int count(Map<String, AtomicInteger> counters, UUID orderId) {
        return count(counters, orderId.toString()).get();
    }

    private static AtomicInteger count(Map<String, AtomicInteger> counters, String key) {
        return counters.computeIfAbsent(key, k -> new AtomicInteger());
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
