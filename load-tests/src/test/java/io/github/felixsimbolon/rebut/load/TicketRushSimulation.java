package io.github.felixsimbolon.rebut.load;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.asLongAs;
import static io.gatling.javaapi.core.CoreDsl.atOnceUsers;
import static io.gatling.javaapi.core.CoreDsl.details;
import static io.gatling.javaapi.core.CoreDsl.doIf;
import static io.gatling.javaapi.core.CoreDsl.during;
import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.global;
import static io.gatling.javaapi.core.CoreDsl.group;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.core.CoreDsl.pause;
import static io.gatling.javaapi.core.CoreDsl.rampUsers;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.Assertion;
import io.gatling.javaapi.core.ChainBuilder;
import io.gatling.javaapi.core.PopulationBuilder;
import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Session;
import io.gatling.javaapi.core.Simulation;
import io.gatling.javaapi.http.HttpProtocolBuilder;
import io.gatling.javaapi.http.HttpRequestActionBuilder;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * A ticket rush: every buyer arrives within a short window, asks for tickets of one category that has
 * far fewer than are wanted, waits for "held" or "sold out", and pays at once if held.
 *
 * Sizes come from system properties so the same simulation is run at growing sizes:
 * -Dbuyers=1000 -Dtickets=200 -DrampSeconds=10.
 *
 * Buyers go through the gateway (-DgatewayUrl), each with a token signed by the test-only key; the category is created
 * on Inventory directly (-DinventoryUrl).
 * With -Dbots=10 that many bots, each with its own buyer id, send POST /orders with a new key in a loop for
 * -DbotSeconds seconds from the start of the rush, for the category the buyers are after.
 *
 * With -DwaitingRoom=true the event gets a waiting room (opened on the gateway's management port, -DmanagementUrl,
 * at -DadmitRate buyers per second) and each buyer joins, polls as told, and orders with the token once admitted.
 * A buyer answered 409 SOLD_OUT by Order's stock gate ends as SOLD_OUT_AT_THE_DOOR, in the CSV and the report.
 * A buyer told SOLD_OUT in the queue stops there. Bots stay as they are: no token.
 * -DopensAtDelay=30 opens that room with an opensAt 30 seconds ahead, so buyers who arrive before it wait in the lobby
 * and are drawn. -Dadaptive=true lets the gateway move the rate between -DminRate and -DmaxRate to keep the p95 of
 * Order's answers under -DtargetP95 (for example 500ms); -DadmitRate is then only where it starts and may be left out.
 * Limits left out take the gateway's defaults. With -DbuyersCsv=<file> one line
 * per buyer (times, queue end, order outcome) is written when the simulation ends.
 */
public class TicketRushSimulation extends Simulation {

    private static final int BUYERS = Integer.getInteger("buyers", 1000);
    private static final int TICKETS = Integer.getInteger("tickets", 200);
    private static final int RAMP_SECONDS = Integer.getInteger("rampSeconds", 10);
    private static final String INVENTORY = System.getProperty("inventoryUrl", "http://localhost:8081");
    private static final String GATEWAY = System.getProperty("gatewayUrl", "http://gateway:8080");
    private static final String MANAGEMENT = System.getProperty("managementUrl", "http://gateway:9081");
    private static final int BOTS = Integer.getInteger("bots", 0);
    private static final int BOT_SECONDS = Integer.getInteger("botSeconds", 20);
    private static final boolean WAITING_ROOM = Boolean.getBoolean("waitingRoom");
    private static final int ADMIT_RATE = Integer.getInteger("admitRate", 0);
    private static final int OPENS_AT_DELAY = Integer.getInteger("opensAtDelay", 0);
    private static final boolean ADAPTIVE = Boolean.getBoolean("adaptive");
    private static final int MIN_RATE = Integer.getInteger("minRate", 0);
    private static final int MAX_RATE = Integer.getInteger("maxRate", 0);
    private static final String TARGET_P95 = System.getProperty("targetP95", "");
    private static final String BUYERS_CSV = System.getProperty("buyersCsv", "");

    /** About how often a status page refreshes; faster polling turns the test into a read benchmark. */
    private static final Duration POLL = Duration.ofSeconds(1);
    /** With POLL this gives an order four minutes to settle before the buyer gives up. */
    private static final int MAX_POLLS = 240;
    /** The queue is polled as the gateway says (1 to 5 s); this lets a buyer wait about ten minutes at most. */
    private static final int MAX_QUEUE_POLLS = 600;

    private static final Set<String> IN_QUEUE = Set.of("LOBBY", "WAITING");
    private static final Set<String> WAITING_FOR_TICKETS = Set.of("PENDING");
    private static final Set<String> WAITING_FOR_PAYMENT =
            Set.of("HELD", "PAYING", "PAYMENT_CHECKING", "CONFIRMING", "REFUND_PENDING");

    private static final String SOLD_OUT = "SOLD_OUT";
    /** Turned away by Order's stock gate before any order row exists; kept apart from SOLD_OUT, which Inventory decided. */
    private static final String SOLD_OUT_AT_THE_DOOR = "SOLD_OUT_AT_THE_DOOR";

    private record Target(String eventId, String categoryId) {
    }

    private static final Target TARGET = createTarget();
    private static final String CATEGORY_ID = TARGET.categoryId();

    /** What each buyer did and when, by buyer id; written out as one CSV line per buyer after the run. */
    private static final Map<String, Map<String, String>> NOTES = new ConcurrentHashMap<>();

    private final HttpProtocolBuilder protocol = http.baseUrl(GATEWAY)
            .contentTypeHeader("application/json")
            .acceptHeader("application/json")
            .shareConnections();

    private final Iterator<Map<String, Object>> buyers = Stream.generate((Supplier<Map<String, Object>>) () -> {
        String buyer = "buyer-" + UUID.randomUUID();
        return Map.<String, Object>of(
                "buyer", buyer,
                "auth", TestTokens.bearer(buyer),
                "key", UUID.randomUUID().toString(),
                "quantity", ThreadLocalRandom.current().nextInt(1, 5),
                "paymentMethod", paymentMethod());
    }).iterator();

    /** Mostly successful payments, with a few of each way a payment can go differently. */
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

    private static ChainBuilder stamp(String field) {
        return exec(session -> {
            note(session, field, Long.toString(System.currentTimeMillis()));
            return session;
        });
    }

    private static ChainBuilder noteFrom(String field, String sessionKey) {
        return exec(session -> {
            if (session.contains(sessionKey)) {
                note(session, field, session.get(sessionKey).toString());
            }
            return session;
        });
    }

    private static void note(Session session, String field, String value) {
        NOTES.computeIfAbsent(session.getString("buyer"), id -> new ConcurrentHashMap<>()).put(field, value);
    }

    private final ChainBuilder readOrder = exec(http("read order")
            .get("/orders/#{orderId}")
            .header("Authorization", "#{auth}")
            .check(status().is(200), jsonPath("$.status").saveAs("status")));

    private ChainBuilder pollWhile(Set<String> statuses) {
        return exec(session -> session.set("polls", 0))
                .exec(asLongAs(session -> statuses.contains(session.getString("status"))
                        && session.getInt("polls") < MAX_POLLS)
                        .on(pause(POLL)
                                .exec(readOrder)
                                .exec(session -> session.set("polls", session.getInt("polls") + 1))));
    }

    private HttpRequestActionBuilder placeOrder(boolean withToken) {
        HttpRequestActionBuilder request = http("place order")
                .post("/orders")
                .header("Authorization", "#{auth}")
                .header("Idempotency-Key", "#{key}")
                .body(StringBody("{\"categoryId\":\"" + CATEGORY_ID + "\",\"quantity\":#{quantity}}"));
        if (withToken) {
            request = request.header("X-Admission-Token", "#{token}");
        }
        // With Order's stock gate on, a sold-out buyer gets 409 and a body whose orderStatus is SOLD_OUT. That is the
        // buyer's final outcome, not a failure; any other 409 body, or any other status, still fails the request.
        return request.check(status().in(202, 409))
                .checkIf((response, session) -> response.status().code() == 202).then(
                        jsonPath("$.orderId").saveAs("orderId"), jsonPath("$.status").saveAs("status"))
                .checkIf((response, session) -> response.status().code() == 409).then(
                        jsonPath("$.orderStatus").is(SOLD_OUT).saveAs("turnedAway"));
    }

    private final ChainBuilder soldOutAtTheDoor = doIf(session -> session.contains("turnedAway"))
            .then(exec(session -> session.set("status", SOLD_OUT_AT_THE_DOOR)));

    // The group durations are the buyer's waiting times: queue wait, request to held or sold out, pay to final result,
    // and the whole way from arrival to the final outcome.
    private ChainBuilder orderToHeldOrSoldOut(boolean withToken) {
        return group("order to held or sold out").on(
                exec(placeOrder(withToken))
                        .exitHereIfFailed()
                        .exec(soldOutAtTheDoor)
                        .exec(stamp("orderDoneMs"))
                        .exec(pollWhile(WAITING_FOR_TICKETS)))
                .exec(noteFrom("firstOutcome", "status"));
    }

    private final ChainBuilder payAndFollow = doIf(session -> "HELD".equals(session.getString("status"))).then(
            group("pay to final result").on(
                    exec(http("pay")
                            .post("/orders/#{orderId}/pay")
                            .header("Authorization", "#{auth}")
                            .body(StringBody("{\"paymentMethod\":\"#{paymentMethod}\"}"))
                            .check(status().is(202), jsonPath("$.status").saveAs("status")))
                            .exec(pollWhile(WAITING_FOR_PAYMENT))));

    private final ChainBuilder joinAndWait = group("queue wait").on(
            exec(session -> session.set("queuePolls", 0))
                    .exec(stamp("joinSentMs"))
                    .exec(http("join queue")
                            .post("/events/" + TARGET.eventId() + "/queue")
                            .header("Authorization", "#{auth}")
                            .check(status().is(200), jsonPath("$.status").saveAs("queue"),
                                    jsonPath("$.position").ofLong().optional().saveAs("position"),
                                    jsonPath("$.pollAfterSeconds").ofInt().optional().saveAs("pollAfter"),
                                    jsonPath("$.admissionToken").optional().saveAs("token")))
                    .exitHereIfFailed()
                    .exec(stamp("joinDoneMs"))
                    .exec(noteFrom("positionAtJoin", "position"))
                    .exec(asLongAs(session -> IN_QUEUE.contains(session.getString("queue"))
                            && session.getInt("queuePolls") < MAX_QUEUE_POLLS)
                            .on(pause(session -> Duration.ofSeconds(Math.max(1, session.getInt("pollAfter"))))
                                    .exec(http("queue status")
                                            .get("/events/" + TARGET.eventId() + "/queue/me")
                                            .header("Authorization", "#{auth}")
                                            .check(status().is(200), jsonPath("$.status").saveAs("queue"),
                                                    jsonPath("$.pollAfterSeconds").ofInt().optional().saveAs("pollAfter"),
                                                    jsonPath("$.admissionToken").optional().saveAs("token")))
                                    .exitHereIfFailed()
                                    .exec(session -> session.set("queuePolls", session.getInt("queuePolls") + 1)))))
            .exec(noteFrom("queueEnd", "queue"))
            .exec(doIf(session -> "ADMITTED".equals(session.getString("queue"))).then(stamp("admittedMs")));

    private final ScenarioBuilder rush = scenario("ticket rush")
            .feed(buyers)
            .exec(stamp("arrivalMs"))
            .exec(session -> {
                note(session, "quantity", session.get("quantity").toString());
                return session;
            })
            .exec(group("arrival to final outcome").on(
                    WAITING_ROOM
                            ? joinAndWait.exec(doIf(session -> "ADMITTED".equals(session.getString("queue")))
                                    .then(orderToHeldOrSoldOut(true).exec(payAndFollow)))
                            : orderToHeldOrSoldOut(false).exec(payAndFollow)))
            .exec(noteFrom("finalStatus", "status"))
            .exec(stamp("endMs"));

    private final Iterator<Map<String, Object>> botIds = Stream.iterate(0, n -> n + 1)
            .<Map<String, Object>>map(n -> Map.of("botAuth", TestTokens.bearer("bot-" + n + "-" + UUID.randomUUID())))
            .iterator();

    // A refusal is a failed check on purpose: the report then counts bot requests (total), accepted orders (OK) and
    // refused ones (KO) under their own request name and error message, apart from the buyers'.
    private final ScenarioBuilder bots = scenario("bots")
            .feed(botIds)
            .exec(during(Duration.ofSeconds(BOT_SECONDS)).on(
                    exec(session -> session.set("botKey", UUID.randomUUID().toString()))
                            .exec(http("bot place order")
                                    .post("/orders")
                                    .header("Authorization", "#{botAuth}")
                                    .header("Idempotency-Key", "#{botKey}")
                                    .body(StringBody("{\"categoryId\":\"" + CATEGORY_ID + "\",\"quantity\":1}"))
                                    .check(status().is(202).name("bot order accepted")))));

    {
        List<PopulationBuilder> populations = new ArrayList<>();
        populations.add(rush.injectOpen(rampUsers(BUYERS).during(Duration.ofSeconds(RAMP_SECONDS))));
        if (BOTS > 0) {
            populations.add(bots.injectOpen(atOnceUsers(BOTS)));
        }
        setUp(populations).protocols(protocol).assertions(assertions());
    }

    @Override
    public void after() {
        writeBuyersCsv();
        closeRoom();
    }

    // With bots the bots' own refusals must not fail the run, so the limit applies to the buyers' requests only.
    // With a room, no bot order may be accepted: the bots send no token.
    private static List<Assertion> assertions() {
        if (BOTS == 0) {
            return List.of(global().failedRequests().percent().lt(1.0));
        }
        String all = "arrival to final outcome";
        List<Assertion> assertions = new ArrayList<>(List.of(
                details(all, "order to held or sold out", "place order").failedRequests().percent().lt(1.0),
                details(all, "order to held or sold out", "read order").failedRequests().percent().lt(1.0),
                details(all, "pay to final result", "pay").failedRequests().percent().lt(1.0),
                details(all, "pay to final result", "read order").failedRequests().percent().lt(1.0)));
        if (WAITING_ROOM) {
            assertions.add(details(all, "queue wait", "join queue").failedRequests().percent().lt(1.0));
            assertions.add(details(all, "queue wait", "queue status").failedRequests().percent().lt(1.0));
            assertions.add(details("bot place order").successfulRequests().count().is(0L));
        }
        return assertions;
    }

    /** Creates the category to fight over, opens its room if asked, and writes the ids where the consistency check finds them. */
    private static Target createTarget() {
        try {
            HttpClient client = HttpClient.newHttpClient();
            String eventId = field(post(client, INVENTORY + "/admin/events",
                    "{\"name\":\"load-" + UUID.randomUUID() + "\"}", 201), "id");
            String categoryId = field(post(client, INVENTORY + "/admin/events/" + eventId + "/categories",
                    "{\"name\":\"general\",\"total\":" + TICKETS + ",\"price\":150000}", 201), "id");
            if (WAITING_ROOM) {
                post(client, MANAGEMENT + "/actuator/waitingroom/" + eventId, roomSettings(), 200);
            }
            // run.sh passes an absolute path: the forked JVM does not start in the module directory.
            Path runFile = Path.of(System.getProperty("runFile", "target/load-run.properties")).toAbsolutePath();
            Files.createDirectories(runFile.getParent());
            Files.writeString(runFile, "category=" + categoryId + "\nevent=" + eventId + "\ntotal=" + TICKETS
                    + "\nbuyers=" + BUYERS + "\nrampSeconds=" + RAMP_SECONDS + "\nwaitingRoom=" + WAITING_ROOM
                    + "\nadmitRate=" + ADMIT_RATE + "\nopensAtDelay=" + OPENS_AT_DELAY + "\nadaptive=" + ADAPTIVE + "\n");
            return new Target(eventId, categoryId);
        } catch (IOException e) {
            throw new IllegalStateException("Could not create the category for the load test", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String roomSettings() {
        if (!ADAPTIVE && ADMIT_RATE < 1) {
            throw new IllegalStateException("-DwaitingRoom=true needs -DadmitRate=<buyers per second> or -Dadaptive=true");
        }
        List<String> fields = new ArrayList<>();
        if (ADMIT_RATE > 0) {
            fields.add("\"rate\":" + ADMIT_RATE);
        }
        if (OPENS_AT_DELAY > 0) {
            fields.add("\"opensAt\":\"" + Instant.now().plusSeconds(OPENS_AT_DELAY) + "\"");
        }
        if (ADAPTIVE) {
            fields.add("\"mode\":\"ADAPTIVE\"");
            if (MIN_RATE > 0) {
                fields.add("\"minRate\":" + MIN_RATE);
            }
            if (MAX_RATE > 0) {
                fields.add("\"maxRate\":" + MAX_RATE);
            }
            if (!TARGET_P95.isEmpty()) {
                fields.add("\"targetP95\":\"" + TARGET_P95 + "\"");
            }
        }
        return "{" + String.join(",", fields) + "}";
    }

    private static void closeRoom() {
        if (!WAITING_ROOM) {
            return;
        }
        try {
            HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(MANAGEMENT + "/actuator/waitingroom/" + TARGET.eventId()))
                    .DELETE().build(), HttpResponse.BodyHandlers.discarding());
        } catch (IOException e) {
            System.err.println("Could not close the room: " + e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static final List<String> CSV_FIELDS = List.of("quantity", "arrivalMs", "joinSentMs", "joinDoneMs",
            "positionAtJoin", "admittedMs", "queueEnd", "orderDoneMs", "firstOutcome", "finalStatus", "endMs");

    /**
     * One line per buyer. The gateway's join counter is not visible from outside, so the join sequence is the order in
     * which the join answers came back; the arrival sequence is the order in which the buyers started.
     */
    private static void writeBuyersCsv() {
        if (BUYERS_CSV.isEmpty()) {
            return;
        }
        List<Map.Entry<String, Map<String, String>>> rows = new ArrayList<>(NOTES.entrySet());
        rows.sort(Comparator.comparingLong(e -> Long.parseLong(e.getValue().getOrDefault("arrivalMs", "0"))));
        List<String> byJoin = rows.stream().filter(e -> e.getValue().containsKey("joinDoneMs"))
                .sorted(Comparator.comparingLong(e -> Long.parseLong(e.getValue().get("joinDoneMs"))))
                .map(Map.Entry::getKey).toList();
        StringBuilder csv = new StringBuilder("buyer,arrivalSeq,joinSeq," + String.join(",", CSV_FIELDS) + "\n");
        int arrivalSeq = 0;
        for (Map.Entry<String, Map<String, String>> row : rows) {
            arrivalSeq++;
            int joinSeq = byJoin.indexOf(row.getKey()) + 1;
            csv.append(row.getKey()).append(',').append(arrivalSeq).append(',').append(joinSeq > 0 ? joinSeq : "");
            for (String field : CSV_FIELDS) {
                csv.append(',').append(row.getValue().getOrDefault(field, ""));
            }
            csv.append('\n');
        }
        try {
            Path file = Path.of(BUYERS_CSV).toAbsolutePath();
            Files.createDirectories(file.getParent());
            Files.writeString(file, csv.toString());
        } catch (IOException e) {
            System.err.println("Could not write " + BUYERS_CSV + ": " + e);
        }
    }

    private static String post(HttpClient client, String url, String json, int expectedStatus) throws IOException, InterruptedException {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != expectedStatus) {
            throw new IllegalStateException("POST " + url + " answered " + response.statusCode() + ": " + response.body());
        }
        return response.body();
    }

    private static String field(String json, String name) {
        Matcher matcher = Pattern.compile("\"" + name + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        if (!matcher.find()) {
            throw new IllegalStateException("No \"" + name + "\" in " + json);
        }
        return matcher.group(1);
    }
}
