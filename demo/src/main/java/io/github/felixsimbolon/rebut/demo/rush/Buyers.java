package io.github.felixsimbolon.rebut.demo.rush;

import io.github.felixsimbolon.rebut.demo.DemoProperties;
import io.github.felixsimbolon.rebut.demo.Upstream;
import io.github.felixsimbolon.rebut.demo.Upstream.Reply;
import io.github.felixsimbolon.rebut.demo.identity.SimTokens;
import io.github.felixsimbolon.rebut.demo.rush.Phases.Phase;
import io.github.felixsimbolon.rebut.demo.rush.RushRun.CategoryRef;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What one buyer and one bot do, modelled on the load test's simulation: a buyer joins the queue if there is a room,
 * orders with the admission token, waits for held or sold out, pays, and follows the order to its end. A bot posts
 * orders in a loop without joining the queue. Both are signed in with tokens minted for simulated buyers.
 */
final class Buyers {

    private static final Set<String> HELD_OR_SOLD_OUT = Set.of("HELD", "SOLD_OUT", "FAILED", "EXPIRED");
    private static final Duration POLL = Duration.ofSeconds(1);
    private static final Duration RETRY = Duration.ofMillis(1500);
    private static final Duration BOT_PAUSE = Duration.ofMillis(100);
    /** How long a buyer keeps trying one step before leaving, like the load test's four minutes of order polls. */
    private static final Duration GIVE_UP = Duration.ofMinutes(4);
    private static final Duration QUEUE_GIVE_UP = Duration.ofMinutes(10);

    /** A buyer ran out of patience for one step. */
    private static final class GaveUp extends Exception {

        GaveUp(String what) {
            super(what);
        }
    }

    private final String gateway;
    private final Upstream http;
    private final JsonMapper json;
    private final EventLog log;
    private final SimTokens tokens;

    Buyers(DemoProperties props, Upstream http, JsonMapper json, EventLog log, SimTokens tokens) {
        this.gateway = props.gatewayUrl();
        this.http = http;
        this.json = json;
        this.log = log;
        this.tokens = tokens;
    }

    // Identity only mints ids that start with rush- or you-, so a simulated buyer can never pass for an account.
    static String buyerId(RushRun run, int index) {
        return "rush-" + run.id + "-" + index;
    }

    static String botId(RushRun run, int index) {
        return "rush-bot-" + run.id + "-" + index;
    }

    void buyer(RushRun run, int index, long arriveAfterMillis) {
        Phase phase = Phase.SCHEDULED;
        OrderRecord record = null;
        try {
            Thread.sleep(arriveAfterMillis);
            String who = buyerId(run, index);
            Random random = ThreadLocalRandom.current();
            int quantity = 1 + random.nextInt(4);
            CategoryRef category = pick(run, random);

            String token = "";
            if (run.request.waitingRoom()) {
                phase = run.phases.move(phase, Phase.QUEUED);
                token = joinQueue(run, who);
                if (token == null) {
                    run.soldOutInQueue.incrementAndGet();
                    phase = run.phases.move(phase, Phase.DONE);
                    return;
                }
            }
            phase = run.phases.move(phase, Phase.ORDERING);

            UUID orderId = null;
            String key = "key-" + run.id + "-" + index;
            long giveUp = System.nanoTime() + GIVE_UP.toNanos();
            while (orderId == null) {
                Reply reply = placeOrder(run.buyerOrders, run.buyerLatency, who, key, category, quantity, token);
                if (reply != null && reply.status() == 202) {
                    orderId = UUID.fromString(json.readTree(reply.body()).path("orderId").asString());
                } else if (reply != null && reply.status() == 403 && run.request.waitingRoom()) {
                    // The token ran out or was refused: back to the end of the line.
                    token = joinQueue(run, who);
                    if (token == null) {
                        run.soldOutInQueue.incrementAndGet();
                        phase = run.phases.move(phase, Phase.DONE);
                        return;
                    }
                } else if (reply != null && reply.status() == 409) {
                    // Order's stock gate turned this buyer away: sold out, and no order exists to follow.
                    phase = run.phases.move(phase, Phase.DONE);
                    return;
                } else if (reply != null && reply.status() < 500 && reply.status() != 429) {
                    log.add("error", "A buyer's order was refused with " + reply.status() + ".");
                    return;
                } else {
                    pause(reply != null && reply.status() == 429 ? retryAfter(reply) : RETRY);
                }
                if (orderId == null && System.nanoTime() > giveUp) {
                    return;
                }
            }
            record = new OrderRecord(orderId, who, quantity);
            run.orders.put(orderId, record);

            String status = await(record, who, HELD_OR_SOLD_OUT);
            if (status.equals("HELD")) {
                phase = run.phases.move(phase, Phase.PAYING);
                pay(orderId, who, paymentMethod());
                await(record, who, OrderRecord.FINAL);
            }
            phase = run.phases.move(phase, Phase.DONE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (GaveUp e) {
            // Left in phase "left": the order, if there is one, is followed by the tracker.
        } catch (RuntimeException e) {
            log.add("error", "A buyer stopped on an unexpected answer: " + e.getMessage());
        } finally {
            if (phase != Phase.DONE) {
                run.phases.move(phase, Phase.LEFT);
            }
            if (record != null) {
                record.buyerDone(true);
            }
        }
    }

    void bot(RushRun run, int index, Duration lasts) {
        String who = botId(run, index);
        long end = System.nanoTime() + lasts.toNanos();
        Random random = ThreadLocalRandom.current();
        try {
            while (System.nanoTime() < end) {
                placeOrder(run.botOrders, run.botLatency, who, UUID.randomUUID().toString(), pick(run, random), 1, "");
                pause(BOT_PAUSE);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** A token, an empty string when the room is closed, or null when the queue says sold out. */
    private String joinQueue(RushRun run, String who) throws InterruptedException, GaveUp {
        String base = gateway + "/events/" + run.eventId + "/queue";
        long giveUp = System.nanoTime() + QUEUE_GIVE_UP.toNanos();
        boolean joined = false;
        while (true) {
            Reply reply = joined ? tryGet(base + "/me", who) : tryPost(base, null, who, Map.of());
            Duration wait = POLL;
            if (reply != null && reply.status() == 200) {
                JsonNode view = json.readTree(reply.body());
                switch (view.path("status").asString()) {
                    case "ADMITTED" -> {
                        return view.path("admissionToken").asString();
                    }
                    case "SOLD_OUT" -> {
                        return null;
                    }
                    case "CLOSED" -> {
                        return "";
                    }
                    case "NOT_IN_QUEUE" -> {
                        joined = false;
                        wait = Duration.ZERO;
                    }
                    default -> {
                        joined = true;
                        wait = Duration.ofSeconds(Math.max(1, view.path("pollAfterSeconds").asLong(1)));
                    }
                }
            } else if (reply != null && (reply.status() == 429 || reply.status() == 503)) {
                wait = retryAfter(reply);
            }
            if (System.nanoTime() > giveUp) {
                throw new GaveUp("queue");
            }
            pause(wait);
        }
    }

    private Reply placeOrder(Tally tally, Latency latency, String who, String key, CategoryRef category, int quantity, String token)
            throws InterruptedException {
        Map<String, String> headers = new HashMap<>();
        headers.put("Idempotency-Key", key);
        if (!token.isEmpty()) {
            headers.put("X-Admission-Token", token);
        }
        String body = json.writeValueAsString(Map.of("categoryId", category.id(), "quantity", quantity));
        // Fetched first, so a slow mint is not counted as the gateway's latency.
        mintedAhead(who);
        long sent = System.nanoTime();
        Reply reply = tryPost(gateway + "/orders", body, who, headers);
        latency.record(System.nanoTime() - sent);
        tally.record(reply == null ? 0 : reply.status());
        return reply;
    }

    private String await(OrderRecord order, String who, Set<String> until) throws InterruptedException, GaveUp {
        long giveUp = System.nanoTime() + GIVE_UP.toNanos();
        while (true) {
            Reply reply = tryGet(gateway + "/orders/" + order.id, who);
            Duration wait = POLL;
            if (reply != null && reply.status() == 200) {
                String status = json.readTree(reply.body()).path("status").asString();
                order.update(status);
                if (until.contains(status)) {
                    return status;
                }
            } else if (reply != null && reply.status() == 429) {
                wait = retryAfter(reply);
            }
            if (System.nanoTime() > giveUp) {
                throw new GaveUp("order " + order.id);
            }
            pause(wait);
        }
    }

    private void pay(UUID orderId, String who, String method) throws InterruptedException, GaveUp {
        String body = json.writeValueAsString(Map.of("paymentMethod", method));
        long giveUp = System.nanoTime() + GIVE_UP.toNanos();
        while (true) {
            Reply reply = tryPost(gateway + "/orders/" + orderId + "/pay", body, who, Map.of());
            if (reply != null && reply.status() == 202) {
                return;
            }
            if (System.nanoTime() > giveUp) {
                throw new GaveUp("pay " + orderId);
            }
            pause(reply != null && reply.status() == 429 ? retryAfter(reply) : RETRY);
        }
    }

    /** Mostly good payments with a few of each way a payment can go differently, as in the load test. */
    private static String paymentMethod() {
        int roll = ThreadLocalRandom.current().nextInt(100);
        if (roll < 85) {
            return "tok_ok";
        }
        if (roll < 93) {
            return "tok_decline";
        }
        return roll < 97 ? "tok_slow" : "tok_no_reply";
    }

    /** Stands are chosen in proportion to their size, so they sell out at about the same time. */
    private static CategoryRef pick(RushRun run, Random random) {
        int roll = random.nextInt(run.request.tickets());
        for (CategoryRef category : run.categories) {
            roll -= category.total();
            if (roll < 0) {
                return category;
            }
        }
        return run.categories.get(0);
    }

    private static Duration retryAfter(Reply reply) {
        return Duration.ofSeconds(reply.retryAfter() == null ? 1 : reply.retryAfter()).plusMillis(250);
    }

    private static void pause(Duration wait) throws InterruptedException {
        if (!wait.isZero()) {
            Thread.sleep(wait);
        }
    }

    private Map<String, String> signed(String who, Map<String, String> headers) throws IOException, InterruptedException {
        Map<String, String> signed = new HashMap<>(headers);
        signed.put("Authorization", "Bearer " + tokens.token(who));
        return signed;
    }

    private void mintedAhead(String who) throws InterruptedException {
        try {
            tokens.token(who);
        } catch (IOException e) {
            // The send that follows fails the same way and is counted there.
        }
    }

    // A refused connection, a timeout or no token is an answer too: callers retry, so it comes back as null.
    private Reply tryGet(String url, String who) throws InterruptedException {
        try {
            return http.get(url, signed(who, Map.of()));
        } catch (IOException e) {
            return null;
        }
    }

    private Reply tryPost(String url, String body, String who, Map<String, String> headers) throws InterruptedException {
        try {
            return http.post(url, body, signed(who, headers));
        } catch (IOException e) {
            return null;
        }
    }
}
