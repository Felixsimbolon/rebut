package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.apache.kafka.common.utils.Utils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.JsonNode;

/**
 * The promises with two of everything. Runs only against the scale stack, and only when asked to with
 * {@code -Drebut.scale=true}: start it with docker-compose.yml, docker-compose.scale.yml and docker-compose.e2e.yml,
 * in that order. Buyers come in through the load balancer; a test that has to know which instance did something reads
 * that instance's own port.
 */
@Tag("scale")
@EnabledIfSystemProperty(named = "rebut.scale", matches = "true")
class ScaleTest extends E2eTest {

    /** docker-compose.e2e.yml holds tickets for 30 s. */
    private static final Duration HOLD_AND_EXPIRY = Duration.ofSeconds(120);
    /** Kafka gives a killed consumer's partitions to another member after its session timeout, 45 s by default. */
    private static final Duration HANDOVER = Duration.ofSeconds(120);
    private static final Duration PUSHED = Duration.ofSeconds(20);
    private static final Duration SAGA = Duration.ofSeconds(60);
    /** Of each topic; messaging.topics.partitions. */
    private static final int PARTITIONS = 3;

    @BeforeAll
    static void everyInstanceIsUp() {
        for (String url : List.of(Stack.INVENTORY, Stack.INVENTORY_2, Stack.ORDER, Stack.ORDER_2, Stack.PAYMENT,
                Stack.PAYMENT_2, Stack.NOTIFICATION, Stack.NOTIFICATION_2, Stack.GATEWAY_MANAGEMENT,
                Stack.GATEWAY_2_MANAGEMENT, Stack.IDENTITY_MANAGEMENT, Stack.IDENTITY_2_MANAGEMENT, Stack.BANK)) {
            Stack.awaitHealthy(url);
        }
    }

    @AfterEach
    void killedInstancesRunAgain() {
        // Starting a running container does nothing.
        Stack.composeAtScale(null, "start", "order-service", "gateway");
        Stack.awaitHealthy(Stack.ORDER);
        Stack.awaitHealthy(Stack.GATEWAY_MANAGEMENT);
    }

    @Test
    void bothSweepersExpireHoldsAndNothingIsSoldTwice() throws Exception {
        int total = 60;
        int buyers = 90;
        double first = 0;
        double second = 0;
        // Which sweeper finds a hold depends on how their one second ticks fall. Holds placed over several seconds
        // come due over several ticks of each; a second or third wave runs only if one sweeper got none of the first.
        for (int wave = 1; wave <= 3 && (first == 0 || second == 0); wave++) {
            Api.Category category = Api.createCategory(total);
            double expiredFirst = Api.metric(Stack.INVENTORY, "inventory_holds_expired_total");
            double expiredSecond = Api.metric(Stack.INVENTORY_2, "inventory_holds_expired_total");
            for (int i = 0; i < buyers; i++) {
                String buyer = buyer();
                Api.placeOrder(buyer, "key-" + buyer, category.categoryId(), 1);
                Thread.sleep(80);
            }
            await().atMost(HOLD_AND_EXPIRY).pollInterval(Duration.ofSeconds(1)).until(() ->
                    Db.orderCountsByStatus(category.categoryId()).getOrDefault("EXPIRED", 0L) == total);
            Consistency.assertSettledAndConsistent(category.categoryId(), total, buyers);

            double byFirst = Api.metric(Stack.INVENTORY, "inventory_holds_expired_total") - expiredFirst;
            double bySecond = Api.metric(Stack.INVENTORY_2, "inventory_holds_expired_total") - expiredSecond;
            assertThat(byFirst + bySecond).as("each hold expired by one sweeper").isEqualTo(total);
            first += byFirst;
            second += bySecond;
            summary("scale sweepers", "wave=" + wave + " expiredByFirst=" + byFirst + " expiredBySecond=" + bySecond);
        }
        assertThat(first).as("holds expired by Inventory 1").isPositive();
        assertThat(second).as("holds expired by Inventory 2").isPositive();
    }

    @Test
    void anOrderInstanceKilledMidRushHandsItsPartitionsToTheOther() throws Exception {
        awaitShared("order-service", "order-service");
        int total = 100;
        Api.Category category = Api.createCategory(total);

        List<Rush.Placed> placed;
        Api.Category after = Api.createCategory(20);
        long handoverSeconds;
        try (Rush rush = new Rush(category.categoryId(), 300, 13)) {
            rush.release();
            Thread.sleep(Duration.ofSeconds(1));
            long killed = System.nanoTime();
            Stack.composeAtScale(null, "kill", "order-service");
            await().atMost(HANDOVER).pollInterval(Duration.ofSeconds(2)).until(() -> {
                Map<String, String> owners = owners("order-service");
                return owners.size() == 2 * PARTITIONS
                        && owners.values().stream().allMatch(client -> client.startsWith("order-service-2"));
            });
            handoverSeconds = Duration.ofNanos(System.nanoTime() - killed).toSeconds();
            placed = rush.awaitAll();

            // Instance 2 alone now reads every partition: orders on all of them are answered and paid.
            for (int i = 0; i < 12; i++) {
                String buyer = buyer();
                UUID orderId = Api.placeOrder(buyer, "key-" + buyer, after.categoryId(), 1);
                Api.awaitOrderStatus(orderId, buyer, "HELD", SAGA);
                Api.pay(orderId, buyer, "tok_ok");
                Api.awaitOrderStatus(orderId, buyer, "CONFIRMED", SAGA);
            }
        }

        long pairs = placed.stream().map(p -> p.buyerId() + "/" + p.key()).distinct().count();
        assertThat(placed.stream().map(Rush.Placed::orderId).distinct().count()).as("one order per buyer").isEqualTo(pairs);
        Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(category.categoryId(), total, (int) pairs);
        Consistency.assertSettledAndConsistent(after.categoryId(), 20, 12);
        summary("scale order killed", "buyers=" + placed.size() + " partitionsMovedAfter=" + handoverSeconds
                + "s settled=" + sorted(outcome.settled()));
    }

    @Test
    void twoGatewaysNeverAdmitMoreThanTheRateInOneTick() {
        int buyers = 60;
        int rate = 4;
        Api.Category category = Api.createCategory(100);
        UUID eventId = category.eventId();
        double admittedFirst = Api.metric(Stack.GATEWAY_MANAGEMENT, "gateway_waitingroom_admitted_total");
        double admittedSecond = Api.metric(Stack.GATEWAY_2_MANAGEMENT, "gateway_waitingroom_admitted_total");
        Api.openRoom(eventId, rate, Duration.ofSeconds(180), Duration.ofSeconds(180));
        try {
            List<String> joined = new ArrayList<>();
            for (int i = 0; i < buyers; i++) {
                joined.add(buyer());
                Api.join(eventId, joined.getLast());
            }
            double tick = Stack.configSeconds("gateway", "tick");
            await().atMost(Duration.ofSeconds(Math.round(buyers / rate * tick) + 60)).pollInterval(Duration.ofSeconds(1))
                    .until(() -> Api.JSON.readTree(Api.roomStatus(eventId).body()).path("queued").asLong() == 0);

            Map<Long, Long> perTick = new TreeMap<>();
            for (Long made : admissionTicks(eventId, joined)) {
                perTick.merge(made, 1L, Long::sum);
            }
            assertThat(perTick.values()).as("buyers admitted per tick, rate %d: %s", rate, perTick)
                    .allSatisfy(count -> assertThat(count).isLessThanOrEqualTo((long) rate));
            assertThat(perTick).as("ticks used").hasSizeGreaterThanOrEqualTo(Math.ceilDiv(buyers, rate));
        } finally {
            Api.closeRoom(eventId);
        }
        double byFirst = Api.metric(Stack.GATEWAY_MANAGEMENT, "gateway_waitingroom_admitted_total") - admittedFirst;
        double bySecond = Api.metric(Stack.GATEWAY_2_MANAGEMENT, "gateway_waitingroom_admitted_total") - admittedSecond;
        assertThat(byFirst + bySecond).as("admitted by the two gateways together").isEqualTo(buyers);
        summary("scale room", "admittedByGateway1=" + byFirst + " admittedByGateway2=" + bySecond);
    }

    @Test
    void theAdaptiveRateChangesOncePerIntervalWithTwoGateways() throws Exception {
        // One ticket, so these orders leave one hold behind and nothing else to wait for.
        UUID ordered = Api.createCategory(1).categoryId();
        UUID eventId = Api.createCategory(10).eventId();
        // gateway.waiting-room.adjust-interval is the health window when left out.
        double interval = Stack.configSeconds("gateway", "health-window");
        int step = (int) Stack.configSeconds("gateway", "rate-step");
        String room = "event=\"" + eventId + "\"";
        try (ScheduledExecutorService orders = Executors.newSingleThreadScheduledExecutor()) {
            orders.scheduleAtFixedRate(() -> Thread.startVirtualThread(() -> order(ordered)), 0, 200, TimeUnit.MILLISECONDS);
            try {
                long opened = System.nanoTime();
                // Every window meets this target, so each adjustment raises the rate by one step.
                Api.openRoom(eventId, Map.of("mode", "ADAPTIVE", "rate", 1, "minRate", 1, "maxRate", 1000,
                        "targetP95", "30s"));
                Thread.sleep(Duration.ofSeconds(Math.round(interval * 8)));

                int rate = Api.JSON.readTree(Api.roomStatus(eventId).body()).path("rate").asInt();
                double changes = Api.metric(Stack.GATEWAY_MANAGEMENT, "gateway_waitingroom_rate_changes_total", room)
                        + Api.metric(Stack.GATEWAY_2_MANAGEMENT, "gateway_waitingroom_rate_changes_total", room);
                double elapsed = (System.nanoTime() - opened) / 1e9;

                assertThat(changes).as("rate changes by both gateways in %.0f s", elapsed)
                        .isBetween(3.0, Math.floor(elapsed / interval) + 1);
                // One change may land between the two reads.
                assertThat(rate).as("rate after %.0f changes", changes)
                        .isBetween(1 + step * ((int) changes - 1), 1 + step * (int) changes);
                summary("scale adaptive", "changes=" + changes + " rate=" + rate + " seconds=" + Math.round(elapsed));
            } finally {
                orders.shutdownNow();
                Api.closeRoom(eventId);
            }
        }
        await().atMost(SAGA).pollInterval(Duration.ofSeconds(1))
                .until(() -> Db.orderCountsByStatus(ordered).getOrDefault("PENDING", 0L) == 0);
        Consistency.assertSettledAndConsistent(ordered, 1, Db.orders(ordered).size());
    }

    @Test
    void aStreamOnOneGatewayHearsWhatTheOtherOrderInstanceProcessed() {
        awaitShared("order-service", "order-service");
        Map<String, String> owners = owners("order-service");
        Set<Integer> ofSecond = java.util.stream.IntStream.range(0, PARTITIONS)
                .filter(p -> owners.getOrDefault("inventory.events-" + p, "").startsWith("order-service-2")
                        && owners.getOrDefault("payment.events-" + p, "").startsWith("order-service-2"))
                .boxed().collect(Collectors.toSet());
        assertThat(ofSecond).as("partitions of both event topics read by Order 2: %s", owners).isNotEmpty();

        Api.Category category = Api.createCategory(100);
        int placed = 0;
        String buyer;
        UUID orderId;
        do {
            buyer = buyer();
            orderId = Api.placeOrder(buyer, "key-" + buyer, category.categoryId(), 1);
            placed++;
        } while (!ofSecond.contains(partition(orderId)) && placed < 60);
        assertThat(ofSecond).as("partition of the order after %d tries", placed).contains(partition(orderId));

        try (EventStream stream = EventStream.open(Stack.GATEWAY_1_DIRECT, "/orders/" + orderId + "/stream", buyer)) {
            stream.awaitStatus("HELD", PUSHED);
            double published = Api.metric(Stack.ORDER_2, "order_status_push_total", "outcome=\"published\"");
            Api.pay(orderId, buyer, "tok_ok");
            // Sooner than gateway.stream.quiet-reread (30 s), so the status was pushed and not read again.
            stream.awaitStatus("CONFIRMED", PUSHED);
            assertThat(Api.metric(Stack.ORDER_2, "order_status_push_total", "outcome=\"published\""))
                    .as("status changes published by Order 2").isGreaterThan(published);
        }
        Consistency.assertSettledAndConsistent(category.categoryId(), 100, placed);
        summary("scale stream", "gateway 1 pushed an order processed by Order 2, found after " + placed + " orders");
    }

    @Test
    void twoNotificationConsumersSendOneNotificationPerOutcome() throws Exception {
        int buyers = 30;
        Api.Category category = Api.createCategory(buyers);
        double first = sent(Stack.NOTIFICATION);
        double second = sent(Stack.NOTIFICATION_2);

        List<Callable<Map.Entry<UUID, String>>> purchases = new ArrayList<>();
        for (int i = 0; i < buyers; i++) {
            String buyer = buyer();
            boolean declined = i % 3 == 0;
            purchases.add(() -> {
                UUID orderId = Api.placeOrder(buyer, "key-" + buyer, category.categoryId(), 1);
                Api.awaitOrderStatus(orderId, buyer, "HELD", SAGA);
                Api.pay(orderId, buyer, declined ? "tok_decline" : "tok_ok");
                String end = declined ? "PAYMENT_FAILED" : "CONFIRMED";
                Api.awaitOrderStatus(orderId, buyer, end, SAGA);
                return Map.entry(orderId, end);
            });
        }
        Map<UUID, String> ends = new HashMap<>();
        together(purchases).forEach(end -> ends.put(end.getKey(), end.getValue()));
        // One row per order and kind, and no order of the category with a second kind.
        Consistency.assertSettledAndConsistent(category.categoryId(), buyers, buyers);
        assertThat(Db.notificationKinds(ends.keySet())).containsExactlyInAnyOrderEntriesOf(
                ends.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> Set.of(e.getValue()))));

        await().atMost(SAGA).pollInterval(Duration.ofSeconds(1)).untilAsserted(() -> assertThat(
                sent(Stack.NOTIFICATION) - first + sent(Stack.NOTIFICATION_2) - second)
                .as("notifications sent by both consumers").isEqualTo(buyers));
        assertThat(sent(Stack.NOTIFICATION) - first).as("sent by Notification 1").isPositive();
        assertThat(sent(Stack.NOTIFICATION_2) - second).as("sent by Notification 2").isPositive();
    }

    @Test
    void aGatewayKilledMidRushLeavesTheOtherAnsweringAndNoOrderDoubled() throws Exception {
        int total = 100;
        Api.Category category = Api.createCategory(total);

        List<Rush.Placed> placed;
        int meanwhile = 5;
        try (Rush rush = new Rush(category.categoryId(), 200, 17)) {
            rush.release();
            Thread.sleep(Duration.ofSeconds(1));
            Stack.composeAtScale(null, "kill", "gateway");
            // One try each: a POST whose connection to the dead gateway cannot be opened goes to the other at once.
            for (int i = 0; i < meanwhile; i++) {
                String buyer = buyer();
                Api.Answer answer = Api.placeOnce(buyer, "key-" + buyer, category.categoryId(), 1);
                assertThat(answer.status()).as("order while a gateway is down: %s", answer.body()).isEqualTo(202);
            }
            placed = rush.awaitAll();
        }

        long pairs = placed.stream().map(p -> p.buyerId() + "/" + p.key()).distinct().count();
        assertThat(placed.stream().map(Rush.Placed::orderId).distinct().count()).as("one order per buyer").isEqualTo(pairs);
        Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(category.categoryId(), total,
                (int) pairs + meanwhile);
        summary("scale gateway killed", "buyers=" + placed.size() + " settled=" + sorted(outcome.settled()));
    }

    @Test
    void theStockGateReconcilesOncePerIntervalWithTwoOrderInstances() throws InterruptedException {
        double interval = Stack.configSeconds("order-service", "reconcile-interval");
        String runs = "order_stockgate_reconcile_runs_total";
        try {
            // Both Order containers are replaced with the gate switched on, and switched back afterwards.
            Stack.composeAtScale("docker-compose.stock-gate.yml",
                    "up", "-d", "--wait", "--no-deps", "order-service", "order-service-2");
            await().atMost(SAGA).pollInterval(Duration.ofSeconds(1))
                    .until(() -> Api.metric(Stack.ORDER, runs) + Api.metric(Stack.ORDER_2, runs) > 0);

            long started = System.nanoTime();
            double before = Api.metric(Stack.ORDER, runs) + Api.metric(Stack.ORDER_2, runs);
            Thread.sleep(Duration.ofSeconds(Math.round(interval * 6)));
            double after = Api.metric(Stack.ORDER, runs) + Api.metric(Stack.ORDER_2, runs);
            double elapsed = (System.nanoTime() - started) / 1e9;

            assertThat(after - before).as("reconciliations by both instances in %.0f s", elapsed)
                    .isBetween(3.0, Math.floor(elapsed / interval) + 1);
            summary("scale stock gate", "reconciliations=" + (after - before) + " seconds=" + Math.round(elapsed));
        } finally {
            Stack.composeAtScale(null, "up", "-d", "--wait", "--no-deps", "order-service", "order-service-2");
            Stack.awaitHealthy(Stack.ORDER);
            Stack.awaitHealthy(Stack.ORDER_2);
        }
    }

    @Test
    void reservedSeatsAreSoldOnceWithTwoInventoryInstances() throws Exception {
        awaitShared("inventory-service", "inventory-service");
        int rows = 5;
        int perRow = 10;
        Api.Category category = Api.createReservedCategory(rows, perRow);
        List<UUID> front = new ArrayList<>();
        for (JsonNode seat : Api.seatMap(category)) {
            if (seat.path("row").asString().equals("A")) {
                front.add(UUID.fromString(seat.path("id").asString()));
            }
        }
        double first = Api.metric(Stack.INVENTORY, "inventory_holds_total");
        double second = Api.metric(Stack.INVENTORY_2, "inventory_holds_total");

        List<Callable<Boolean>> buyers = new ArrayList<>();
        for (int i = 0; i < 90; i++) {
            String buyer = buyer();
            // Two thirds fight over the front row, where neighbours share a seat; the rest take the best free pair.
            List<UUID> wanted = i < 60 ? List.of(front.get((i + 1) % perRow), front.get(i % perRow)) : null;
            buyers.add(() -> {
                UUID orderId = wanted != null
                        ? Api.placeSeats(buyer, "key-" + buyer, category.categoryId(), wanted)
                        : Api.placeBest(buyer, "key-" + buyer, category.categoryId(), 2);
                await().atMost(SAGA).pollInterval(Duration.ofMillis(500))
                        .until(() -> !"PENDING".equals(Api.getOrder(orderId, buyer).path("status").asString()));
                if ("HELD".equals(Api.getOrder(orderId, buyer).path("status").asString())) {
                    Api.pay(orderId, buyer, "tok_ok");
                }
                return true;
            });
        }
        together(buyers);

        // No seat sold twice and every taken seat owned by one hold, checked while it settles too.
        Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(category.categoryId(), rows * perRow, 90);
        assertThat(Api.metric(Stack.INVENTORY, "inventory_holds_total") - first).as("holds answered by Inventory 1")
                .isPositive();
        assertThat(Api.metric(Stack.INVENTORY_2, "inventory_holds_total") - second).as("holds answered by Inventory 2")
                .isPositive();
        summary("scale reserved", "seats=" + rows * perRow + " settled=" + sorted(outcome.settled()));
    }

    @Test
    void aResaleBoughtThroughEitherOrderInstancePaysTheSellerOnceAndTheTicketHasOneOwner() throws Exception {
        Api.Category category = Api.createCategory(10);
        String[] orders = {Stack.ORDER, Stack.ORDER_2};

        // Once each way round: one instance takes a buyer's reservation, the other the payment of the winner.
        for (int round = 0; round < 2; round++) {
            String seller = buyer();
            UUID listing = list(seller, buyTicket(category, seller));
            String[] buyers = {buyer(), buyer()};
            List<Callable<Api.Answer>> reservations = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                String instance = orders[(round + i) % 2];
                String buyer = buyers[i];
                reservations.add(() -> reserve(instance, buyer, listing));
            }
            List<Api.Answer> answers = together(reservations);
            assertThat(answers).extracting(Api.Answer::status).containsExactlyInAnyOrder(201, 409);
            int winner = answers.get(0).status() == 201 ? 0 : 1;
            UUID resale = resaleId(answers.get(winner));

            pay(orders[(round + winner + 1) % 2], buyers[winner], resale);

            awaitResale(resale, buyers[winner], "COMPLETED", SAGA);
            assertThat(Api.tickets(seller)).as("the seller's tickets").isEmpty();
            assertThat(Api.tickets(buyers[winner])).as("the buyer's tickets").hasSize(1);
            assertThat(Api.tickets(buyers[1 - winner])).as("the other buyer's tickets").isEmpty();
        }

        // A reservation left to run out is given back by whichever instance's sweeper finds it, and sells afterwards.
        String seller = buyer();
        UUID listing = list(seller, buyTicket(category, seller));
        String late = buyer();
        UUID abandoned = resaleId(reserve(Stack.ORDER, late, listing));
        awaitResale(abandoned, late, "EXPIRED", SAGA);
        String next = buyer();
        UUID resale = resaleId(reserve(Stack.ORDER_2, next, listing));
        pay(Stack.ORDER, next, resale);
        awaitResale(resale, next, "COMPLETED", SAGA);
        assertThat(Api.tickets(next)).hasSize(1);

        // Every ticket has one owner, and each completed resale one payout to its seller, after the ticket moved.
        Consistency.assertSettledAndConsistent(category.categoryId(), 10, 3);
        summary("scale resale", "three resales across both Order instances, each seller paid once");
    }

    private static String buyer() {
        return "buyer-" + UUID.randomUUID();
    }

    private static double sent(String notification) {
        return Api.metric(notification, "notification_sent_total");
    }

    private static void order(UUID categoryId) {
        String buyer = "load-" + UUID.randomUUID();
        try {
            Api.placeOnce(buyer, "key-" + buyer, categoryId, 1);
        } catch (IOException e) {
            // One order less in the window is no harm.
        }
    }

    /** Buys one ticket through the load balancer and returns its id. */
    private static UUID buyTicket(Api.Category category, String buyer) {
        UUID order = Api.placeOrder(buyer, UUID.randomUUID().toString(), category.categoryId(), 1);
        Api.awaitOrderStatus(order, buyer, "HELD", SAGA);
        Api.pay(order, buyer, "tok_ok");
        Api.awaitOrderStatus(order, buyer, "CONFIRMED", SAGA);
        return UUID.fromString(Api.tickets(buyer).get(0).path("ticketId").asString());
    }

    private static UUID list(String seller, UUID ticket) {
        Api.Answer listed = Api.write(seller, "/tickets/" + ticket + "/listing", Map.of("price", 150_000), null);
        assertThat(listed.status()).as(listed.body()).isEqualTo(201);
        return UUID.fromString(Api.JSON.readTree(listed.body()).path("listing").path("listingId").asString());
    }

    private static Api.Answer reserve(String orderUrl, String buyer, UUID listing) {
        return Api.writeToOrder(orderUrl, buyer, "/listings/" + listing + "/reserve", null, UUID.randomUUID().toString());
    }

    private static UUID resaleId(Api.Answer reserved) {
        assertThat(reserved.status()).as(reserved.body()).isEqualTo(201);
        return UUID.fromString(Api.JSON.readTree(reserved.body()).path("resaleId").asString());
    }

    private static void pay(String orderUrl, String buyer, UUID resale) {
        Api.Answer paid = Api.writeToOrder(orderUrl, buyer, "/resales/" + resale + "/pay",
                Map.of("paymentMethod", "tok_ok"), null);
        assertThat(paid.status()).as(paid.body()).isEqualTo(202);
    }

    private static void awaitResale(UUID resale, String buyer, String status, Duration timeout) {
        await().atMost(timeout).pollInterval(Duration.ofSeconds(1))
                .until(() -> status.equals(Api.resale(resale, buyer).path("status").asString()));
    }

    /** The tick each buyer's token was made in, read in one call. */
    private static List<Long> admissionTicks(UUID eventId, List<String> buyers) {
        String script = "local ticks = {} for i, key in ipairs(KEYS) do ticks[i] = redis.call('HGET', key, 'tick') end "
                + "return ticks";
        List<String> args = new ArrayList<>(List.of("EVAL", script, String.valueOf(buyers.size())));
        buyers.forEach(buyer -> args.add("wr:token:" + eventId + ":" + buyer));
        List<String> lines = Stack.redisCli(args.toArray(String[]::new)).strip().lines().toList();
        assertThat(lines).as("one tick per buyer").hasSize(buyers.size());
        return lines.stream().map(line -> Long.parseLong(line.strip())).toList();
    }

    /** The partition Kafka's default partitioner gives a message keyed by this order id. */
    private static int partition(UUID orderId) {
        byte[] key = orderId.toString().getBytes(StandardCharsets.UTF_8);
        return Utils.toPositive(Utils.murmur2(key)) % PARTITIONS;
    }

    /**
     * Each partition the group reads, as topic-partition, and the client id of the member that has it, "-" when none.
     * The describe command's lines are: group, topic, partition, offsets, consumer id, host, client id.
     */
    private static Map<String, String> owners(String group) {
        // A small heap: the command is a second JVM in the broker's container.
        String output = Stack.composeAtScale(null, "exec", "-T", "-e", "KAFKA_HEAP_OPTS=-Xmx128m", "kafka",
                "/opt/kafka/bin/kafka-consumer-groups.sh", "--bootstrap-server", "kafka:29092",
                "--describe", "--group", group);
        Map<String, String> owners = new TreeMap<>();
        for (String line : output.lines().toList()) {
            String[] columns = line.strip().split("\\s+");
            if (columns.length > 3 && columns[0].equals(group) && !columns[1].endsWith(".DLT")) {
                owners.put(columns[1] + "-" + columns[2], columns[columns.length - 1]);
            }
        }
        return owners;
    }

    /** Waits until both instances of a service read partitions of its group, as they do some seconds after a restart. */
    private static void awaitShared(String group, String service) {
        await().atMost(HANDOVER).pollInterval(Duration.ofSeconds(2)).until(() -> {
            var clients = owners(group).values();
            return clients.stream().anyMatch(client -> client.startsWith(service + "-1"))
                    && clients.stream().anyMatch(client -> client.startsWith(service + "-2"));
        });
    }

    /** Every call on its own virtual thread; the results in the order of the calls. Gives up after five minutes. */
    private static <T> List<T> together(List<Callable<T>> calls) throws InterruptedException {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<T> results = new ArrayList<>();
            // Calls still running at the deadline are cancelled.
            for (Future<T> future : pool.invokeAll(calls, 5, TimeUnit.MINUTES)) {
                results.add(future.get());
            }
            return results;
        } catch (ExecutionException e) {
            throw new AssertionError("A call failed", e.getCause());
        }
    }
}
