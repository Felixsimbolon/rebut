package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

class WaitingRoomTest extends E2eTest {

    /**
     * Writes of the last two seconds before a kill may be missing after the restart. With appendfsync everysec Redis
     * fsyncs once a second, and its documentation allows a write to wait up to a second more behind a slow fsync.
     */
    private static final Duration LOSS_WINDOW = Duration.ofSeconds(2);

    private record Joined(String buyerId, int quantity, long pollAfterSeconds) {
    }

    @Test
    void rushThroughTheRoomAdmitsInJoinOrderAtTheConfiguredRate() throws Exception {
        int total = 100;
        int buyers = 40;
        int rate = 5;
        double tickSeconds = Stack.configSeconds("gateway", "tick");
        Api.Category category = Api.createCategory(total);
        UUID eventId = category.eventId();
        Api.openRoom(eventId, rate, Duration.ofSeconds(120), Duration.ofSeconds(60));
        try {
            long joinStart = System.nanoTime();
            List<Joined> joined = joinOneAfterAnother(eventId, buyers, 1234);
            double rejectedBefore = Api.gatewayCounter("gateway_waitingroom_tokens_rejected_total");

            List<RoomBuyer.Result> results = runBuyers(category, joined);

            assertThat(results).as("every buyer").hasSize(buyers).allSatisfy(result -> {
                assertThat(result.queueEnd()).as("queue end of %s", result.buyerId()).isEqualTo("ADMITTED");
                assertThat(result.orderStatus()).as("order of %s", result.buyerId()).isEqualTo("CONFIRMED");
            });

            // The tick each token was made in is read from Redis: a buyer's poll can come up to a few seconds after the
            // admission, which would blur both the order and the count per tick that these two checks are about.
            List<String> joinOrder = joined.stream().map(Joined::buyerId).toList();
            List<Long> ticks = admissionTicks(eventId, joinOrder);
            for (int i = 1; i < ticks.size(); i++) {
                assertThat(ticks.get(i)).as("admission tick of buyer %d, who joined after buyer %d", i, i - 1)
                        .isGreaterThanOrEqualTo(ticks.get(i - 1));
            }
            Map<Long, Long> perTick = new TreeMap<>();
            ticks.forEach(tick -> perTick.merge(tick, 1L, Long::sum));
            assertThat(perTick.values()).as("buyers admitted per tick, rate %d: %s", rate, perTick)
                    .allSatisfy(count -> assertThat(count).isLessThanOrEqualTo((long) rate));
            long minimumTicks = Math.ceilDiv(buyers, rate);
            assertThat(perTick).as("ticks needed for %d buyers at %d per tick", buyers, rate).hasSizeGreaterThanOrEqualTo((int) minimumTicks);

            // What a buyer saw can only be late, never early, so the last one cannot have seen its token sooner than
            // the last tick of the schedule allows.
            long lastSeen = results.stream().mapToLong(RoomBuyer.Result::admittedAtNanos).max().orElseThrow();
            double secondsToLast = (lastSeen - joinStart) / 1e9;
            assertThat(secondsToLast).as("seconds from the first join until the last buyer saw its token")
                    .isGreaterThanOrEqualTo((minimumTicks - 1) * tickSeconds);

            // Only a token of the same buyer opens POST /orders.
            RoomBuyer.Result first = results.get(0);
            RoomBuyer.Result second = results.get(1);
            String outsider = "outsider-" + UUID.randomUUID();
            assertThat(orderStatus(outsider, category, null)).as("buyer who never joined, no token").isEqualTo(403);
            assertThat(orderStatus(outsider, category, first.token())).as("buyer who never joined, another's token").isEqualTo(403);
            assertThat(orderStatus(second.buyerId(), category, first.token())).as("admitted buyer with another's token").isEqualTo(403);
            assertThat(orderStatus(first.buyerId(), category, null)).as("admitted buyer, no token").isEqualTo(403);
            assertThat(Api.gatewayCounter("gateway_waitingroom_tokens_rejected_total") - rejectedBefore)
                    .as("403s the gateway counted").isEqualTo(4);
            assertThat(Db.countOrdersByBuyer(outsider)).as("orders of the buyer without a place").isZero();

            Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(category.categoryId(), total, buyers);
            summary("room rush", "buyers=" + buyers + " rate=" + rate + " perTick=" + perTick + " secondsToLast="
                    + Math.round(secondsToLast * 10) / 10.0 + " settled=" + sorted(outcome.settled()));
        } finally {
            Api.closeRoom(eventId);
        }
    }

    @Test
    void redisKilledMidQueueKeepsPlacesAndTheRoomComesBack() throws Exception {
        // Guards the compose setting this test depends on.
        assertThat(Stack.redisCli("config", "get", "appendonly")).as("appendonly").contains("yes");
        assertThat(Stack.redisCli("config", "get", "maxmemory-policy")).as("maxmemory-policy").contains("volatile-lru");

        int total = 100;
        int buyers = 30;
        Api.Category category = Api.createCategory(total);
        UUID eventId = category.eventId();
        // Abandon after longer than the outage, so the places are not dropped for lack of polling while Redis is away.
        Api.openRoom(eventId, 2, Duration.ofSeconds(300), Duration.ofSeconds(120));
        try {
            List<Joined> joined = joinOneAfterAnother(eventId, buyers, 99);
            List<String> joinOrder = joined.stream().map(Joined::buyerId).toList();

            sleep(Duration.ofSeconds(4));
            Map<String, Api.QueueView> early = pollAll(eventId, joinOrder);
            long earlyDoneAt = System.nanoTime();
            sleep(Duration.ofSeconds(3));
            Map<String, Api.QueueView> last = pollAll(eventId, joinOrder);
            assertThat(statuses(last, "ADMITTED")).as("buyers admitted before the kill").isNotEmpty();
            assertThat(statuses(last, "WAITING")).as("buyers still waiting at the kill").isNotEmpty();

            long killIssuedAt = System.nanoTime();
            Stack.kill("redis");
            assertThat(Duration.ofNanos(killIssuedAt - earlyDoneAt)).as("age of the first snapshot at the kill")
                    .isGreaterThan(LOSS_WINDOW);

            String waiting = statuses(last, "WAITING").getFirst();
            String admitted = statuses(last, "ADMITTED").getFirst();
            Api.QueueView downStatus = await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(500))
                    .until(() -> Api.queueStatus(eventId, waiting), Api.QueueView::unavailable);
            assertThat(downStatus.retryAfter()).as("Retry-After of the queue status while Redis is down").isNotNull();
            Api.QueueView joinDuringOutage = Api.join(eventId, "latecomer-" + UUID.randomUUID());
            assertThat(joinDuringOutage.unavailable()).as("join while Redis is down").isTrue();
            assertThat(joinDuringOutage.retryAfter()).as("Retry-After of a join while Redis is down").isNotNull();
            Api.Answer order = Api.placeOnce(admitted, "key-" + admitted, category.categoryId(), 1, last.get(admitted).token());
            assertThat(order.status()).as("roomed order with a good token while Redis is down").isEqualTo(503);
            assertThat(order.retryAfter()).as("Retry-After of the order").isNotNull();

            Stack.start("redis");
            Stack.awaitRedis();
            await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofSeconds(1))
                    .until(() -> !Api.queueStatus(eventId, waiting).unavailable());
            Api.Answer room = Api.roomStatus(eventId);
            assertThat(room.status()).as("room status after the restart: %s", room.body()).isEqualTo(200);
            assertThat(Api.JSON.readTree(room.body()).path("open").asBoolean()).as("room still open").isTrue();
            assertThat(Api.JSON.readTree(room.body()).path("rate").asInt()).as("room rate kept").isEqualTo(2);

            Map<String, Api.QueueView> after = pollAll(eventId, joinOrder);
            List<String> lostInWindow = new ArrayList<>();
            for (String buyer : joinOrder) {
                Api.QueueView was = last.get(buyer);
                Api.QueueView now = after.get(buyer);
                if (early.get(buyer).status().equals("ADMITTED")) {
                    // Older than the loss window: this is real loss if it is gone.
                    assertThat(now.status()).as("%s was admitted before the loss window", buyer).isEqualTo("ADMITTED");
                    assertThat(now.token()).as("token of %s", buyer).isEqualTo(early.get(buyer).token());
                }
                assertThat(now.status()).as("%s was in the queue before the loss window", buyer).isNotEqualTo("NOT_IN_QUEUE");
                if (was.status().equals("ADMITTED") && !(now.status().equals("ADMITTED") && now.token().equals(was.token()))) {
                    lostInWindow.add(buyer);
                }
            }
            // The queue is first in, first out, so whoever is waiting stands in join order and behind everyone admitted.
            List<String> stillWaiting = joinOrder.stream().filter(b -> after.get(b).status().equals("WAITING")).toList();
            assertThat(stillWaiting).as("buyers still waiting after the restart").isNotEmpty();
            assertThat(stillWaiting.stream().sorted((a, b) -> Long.compare(after.get(a).position(), after.get(b).position())).toList())
                    .as("waiting buyers ordered by position").isEqualTo(stillWaiting);
            int lastAdmittedIndex = -1;
            for (int i = 0; i < joinOrder.size(); i++) {
                if (after.get(joinOrder.get(i)).status().equals("ADMITTED")) {
                    lastAdmittedIndex = i;
                }
            }
            int firstWaitingIndex = joinOrder.indexOf(stillWaiting.getFirst());
            assertThat(lastAdmittedIndex).as("admitted buyers all joined before every waiting buyer").isLessThan(firstWaitingIndex);

            // Admission resumes: everyone is let in eventually.
            Map<String, String> tokens = new LinkedHashMap<>();
            await().atMost(Duration.ofSeconds(90)).pollInterval(Duration.ofSeconds(1)).until(() -> {
                Map<String, Api.QueueView> now = pollAll(eventId, joinOrder);
                for (String buyer : joinOrder) {
                    Api.QueueView view = now.get(buyer);
                    if (view.status().equals("ADMITTED")) {
                        tokens.put(buyer, view.token());
                    } else {
                        assertThat(view.status()).as("%s while waiting for the rest", buyer).isEqualTo("WAITING");
                    }
                }
                return tokens.size() == buyers;
            });

            List<RoomBuyer.Result> results = orderAll(category, joined, tokens);
            assertThat(results).allSatisfy(r -> assertThat(r.orderStatus()).as("order of %s", r.buyerId()).isEqualTo("CONFIRMED"));
            Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(category.categoryId(), total, buyers);
            summary("room redis killed", "buyers=" + buyers + " admittedBeforeKill=" + statuses(last, "ADMITTED").size()
                    + " waitingAfterRestart=" + stillWaiting.size() + " admissionsLostInLastWindow=" + lostInWindow.size()
                    + " settled=" + sorted(outcome.settled()));
        } finally {
            Api.closeRoom(eventId);
        }
    }

    @Test
    void remainingBuyersAreToldSoldOutWithinTheCheckIntervalPlusTheCacheLifetime() throws Exception {
        int total = 10;
        int buyers = 60;
        double checkInterval = Stack.configSeconds("gateway", "sold-out-check-interval");
        double cacheTtl = Stack.configSeconds("inventory-service", "ttl");
        double tick = Stack.configSeconds("gateway", "tick");
        double maxPoll = Stack.configSeconds("gateway", "max-poll-seconds");
        // The flag can wait for the next check and for a cached list to expire; the admitter runs on ticks and a buyer
        // hears it on its next poll. Three seconds more cover the request times of a busy laptop.
        double boundSeconds = checkInterval + cacheTtl + tick + maxPoll + 3;

        Api.Category category = Api.createCategory(total);
        UUID eventId = category.eventId();
        Api.openRoom(eventId, 2, Duration.ofSeconds(120), Duration.ofSeconds(60));
        try {
            List<Joined> joined = joinOneAfterAnother(eventId, buyers, 7, 1);
            List<RoomBuyer.Result> results;
            long soldOutAt;
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<RoomBuyer.Result>> futures = submit(pool, category, joined);
                await().atMost(Duration.ofSeconds(90)).pollInterval(Duration.ofMillis(100))
                        .until(() -> Db.counters(category.categoryId()).available() == 0);
                soldOutAt = System.nanoTime();
                results = collect(futures);
            }

            List<RoomBuyer.Result> told = results.stream().filter(r -> r.queueEnd().equals("SOLD_OUT")).toList();
            List<RoomBuyer.Result> ordered = results.stream().filter(r -> r.orderId() != null).toList();
            assertThat(told).as("buyers told SOLD_OUT in the queue").isNotEmpty();
            assertThat(told.size() + ordered.size()).as("every buyer was told or ordered").isEqualTo(buyers);
            double slowest = told.stream().mapToLong(r -> r.soldOutAtNanos() - soldOutAt).max().orElseThrow() / 1e9;
            assertThat(slowest).as("seconds from the last ticket until the last waiting buyer was told SOLD_OUT, bound %.0f", boundSeconds)
                    .isLessThanOrEqualTo(boundSeconds);

            Set<String> orderers = new HashSet<>();
            Db.orders(category.categoryId()).forEach(order -> orderers.add(order.buyerId()));
            assertThat(told).as("buyers told SOLD_OUT never ordered").noneMatch(r -> orderers.contains(r.buyerId()));
            assertThat(ordered.stream().filter(r -> r.orderStatus().equals("CONFIRMED")).count())
                    .as("tickets sold, one per buyer").isEqualTo(total);

            Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(category.categoryId(), total, ordered.size());
            summary("room sold out", "told=" + told.size() + " ordered=" + ordered.size() + " slowestToldSeconds="
                    + Math.round(slowest * 10) / 10.0 + " bound=" + boundSeconds + " settled=" + sorted(outcome.settled()));
        } finally {
            Api.closeRoom(eventId);
        }
    }

    /** Joins are issued one after another so the join order is known exactly; 40 of them take well under a second. */
    private static List<Joined> joinOneAfterAnother(UUID eventId, int buyers, long seed) {
        return joinOneAfterAnother(eventId, buyers, seed, 2);
    }

    private static List<Joined> joinOneAfterAnother(UUID eventId, int buyers, long seed, int maxQuantity) {
        Random random = new Random(seed);
        String run = UUID.randomUUID().toString().substring(0, 8);
        List<Joined> joined = new ArrayList<>();
        for (int i = 0; i < buyers; i++) {
            String buyerId = "buyer-" + run + "-" + i;
            Api.QueueView view = Api.join(eventId, buyerId);
            assertThat(view.status()).as("join answer of %s", buyerId).isEqualTo("WAITING");
            joined.add(new Joined(buyerId, 1 + random.nextInt(maxQuantity), view.pollAfterSeconds()));
        }
        return joined;
    }

    private static List<RoomBuyer.Result> runBuyers(Api.Category category, List<Joined> joined) {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            return collect(submit(pool, category, joined));
        }
    }

    private static List<Future<RoomBuyer.Result>> submit(ExecutorService pool, Api.Category category, List<Joined> joined) {
        List<Future<RoomBuyer.Result>> futures = new ArrayList<>();
        for (Joined buyer : joined) {
            futures.add(pool.submit(() -> RoomBuyer.run(category, buyer.buyerId(), buyer.quantity(), buyer.pollAfterSeconds())));
        }
        return futures;
    }

    private static List<RoomBuyer.Result> orderAll(Api.Category category, List<Joined> joined, Map<String, String> tokens) {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<RoomBuyer.Result>> futures = new ArrayList<>();
            for (Joined buyer : joined) {
                futures.add(pool.submit(() -> RoomBuyer.order(category, buyer.buyerId(), buyer.quantity(),
                        tokens.get(buyer.buyerId()), 0)));
            }
            return collect(futures);
        }
    }

    private static List<RoomBuyer.Result> collect(List<Future<RoomBuyer.Result>> futures) {
        List<RoomBuyer.Result> results = new ArrayList<>();
        for (Future<RoomBuyer.Result> future : futures) {
            try {
                results.add(future.get(300, TimeUnit.SECONDS));
            } catch (ExecutionException e) {
                throw new AssertionError("A buyer in the room failed", e.getCause());
            } catch (TimeoutException e) {
                throw new AssertionError("A buyer in the room did not finish within 300 seconds", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for the buyers", e);
            }
        }
        return results;
    }

    private static Map<String, Api.QueueView> pollAll(UUID eventId, List<String> buyers) {
        Map<String, Api.QueueView> views = new HashMap<>();
        for (String buyer : buyers) {
            Api.QueueView view = Api.queueStatus(eventId, buyer);
            assertThat(view.unavailable()).as("queue status of %s", buyer).isFalse();
            views.put(buyer, view);
        }
        return views;
    }

    private static List<String> statuses(Map<String, Api.QueueView> views, String status) {
        return views.entrySet().stream().filter(e -> e.getValue().status().equals(status)).map(Map.Entry::getKey).sorted().toList();
    }

    private static int orderStatus(String buyerId, Api.Category category, String token) {
        try {
            return Api.placeOnce(buyerId, "key-" + UUID.randomUUID(), category.categoryId(), 1, token).status();
        } catch (IOException e) {
            throw new AssertionError("Order of " + buyerId + " failed", e);
        }
    }

    /** The tick each buyer's admission token was made in, in the order of the buyers given. */
    private static List<Long> admissionTicks(UUID eventId, List<String> buyers) {
        String script = "local r={} for i,k in ipairs(KEYS) do r[i]=redis.call('HGET',k,'tick') or '' end return r";
        List<String> args = new ArrayList<>(List.of("EVAL", script, String.valueOf(buyers.size())));
        buyers.forEach(buyer -> args.add("wr:token:" + eventId + ":" + buyer));
        String[] lines = Stack.redisCli(args.toArray(String[]::new)).strip().split("\\R");
        assertThat(lines).as("one tick per buyer").hasSize(buyers.size());
        List<Long> ticks = new ArrayList<>();
        for (String line : lines) {
            ticks.add(Long.parseLong(line.strip()));
        }
        return ticks;
    }

    private static void sleep(Duration pause) {
        try {
            Thread.sleep(pause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted", e);
        }
    }
}
