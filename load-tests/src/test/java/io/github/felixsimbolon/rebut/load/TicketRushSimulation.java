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
import static io.gatling.javaapi.http.HttpDsl.sse;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.Assertion;
import io.gatling.javaapi.core.ChainBuilder;
import io.gatling.javaapi.core.PopulationBuilder;
import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Session;
import io.gatling.javaapi.core.Simulation;
import io.gatling.javaapi.http.HttpProtocolBuilder;
import io.gatling.javaapi.http.HttpRequestActionBuilder;
import io.gatling.javaapi.http.SseMessageCheck;
import io.gatling.http.action.sse.SseInboundMessage;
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
 *
 * <p>-Dreserved=true rushes numbered seats instead, 20 to a row: -DexactShare percent of the buyers (50 by default)
 * each name neighbouring seats among the first -DfrontSeats (40), so they fight for the same ones, and the rest ask
 * for the best available. A buyer who loses a seat ends as FAILED.
 *
 * <p>
 * With -Dpush=true a buyer holds the gateway's event streams instead of polling: the queue stream while in the queue,
 * then the order stream. The default is polling. A buyer whose stream is refused (503 at the gateway's limit) counts it
 * as failed and polls.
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
    private static final boolean RESERVED = Boolean.getBoolean("reserved");
    private static final int EXACT_SHARE = Integer.getInteger("exactShare", 50);
    private static final int FRONT_SEATS = Integer.getInteger("frontSeats", 40);
    private static final int SEATS_PER_ROW = 20;
    private static final boolean PUSH = Boolean.getBoolean("push");

    /** About how often a status page refreshes; faster polling turns the test into a read benchmark. */
    private static final Duration POLL = Duration.ofSeconds(1);
    /** With POLL this gives an order four minutes to settle before the buyer gives up. */
    private static final int MAX_POLLS = 240;
    /** The queue is polled as the gateway says (1 to 5 s); this lets a buyer wait about ten minutes at most. */
    private static final int MAX_QUEUE_POLLS = 600;
    /** How often a buyer holding a stream looks at what has arrived on it; this sends nothing. */
    private static final Duration STREAM_LOOK = Duration.ofMillis(200);
    /** The status in a stream message, which Gatling hands over as the JSON of the whole event. */
    private static final Pattern STREAM_STATUS = Pattern.compile("\"status\":\"([A-Z_]+)\"");
    private static final Pattern STREAM_TOKEN = Pattern.compile("\"admissionToken\":\"([^\"]+)\"");

    private static final Set<String> IN_QUEUE = Set.of("LOBBY", "WAITING");
    private static final Set<String> WAITING_FOR_TICKETS = Set.of("PENDING");
    private static final Set<String> WAITING_FOR_PAYMENT =
            Set.of("HELD", "PAYING", "PAYMENT_CHECKING", "CONFIRMING", "REFUND_PENDING");

    private static final String SOLD_OUT = "SOLD_OUT";
    /** Turned away by Order's stock gate before any order row exists; kept apart from SOLD_OUT, which Inventory decided. */
    private static final String SOLD_OUT_AT_THE_DOOR = "SOLD_OUT_AT_THE_DOOR";

    /** {@code frontSeats} is empty unless the run is over numbered seats. */
    private record Target(String eventId, String categoryId, List<String> frontSeats) {
    }

    private static final Target TARGET = createTarget();
    private static final String CATEGORY_ID = TARGET.categoryId();

    /** What each buyer did and when, by buyer id; written out as one CSV line per buyer after the run. */
    private static final Map<String, Map<String, String>> NOTES = new ConcurrentHashMap<>();

    private final HttpProtocolBuilder protocol = http.baseUrl(GATEWAY)
            .contentTypeHeader("application/json")
            .acceptHeader("application/json")
            .shareConnections()
            .sseUnmatchedInboundMessageBufferSize(20);

    private final Iterator<Map<String, Object>> buyers = Stream.generate((Supplier<Map<String, Object>>) () -> {
        String buyer = "buyer-" + UUID.randomUUID();
        int quantity = ThreadLocalRandom.current().nextInt(1, 5);
        return Map.<String, Object>of(
                "buyer", buyer,
                "auth", TestTokens.bearer(buyer),
                "key", UUID.randomUUID().toString(),
                "quantity", quantity,
                "seatOrder", RESERVED ? seatOrder(quantity) : "",
                "paymentMethod", paymentMethod());
    }).iterator();

    /** The body of one buyer's order for numbered seats: either neighbouring front seats by id, or the best free ones. */
    private static String seatOrder(int quantity) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        String category = "{\"categoryId\":\"" + CATEGORY_ID + "\",";
        List<String> front = TARGET.frontSeats();
        if (random.nextInt(100) >= EXACT_SHARE) {
            return category + "\"quantity\":" + quantity + ",\"bestAvailable\":true}";
        }
        int first = random.nextInt(front.size());
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < Math.min(quantity, front.size()); i++) {
            ids.add("\"" + front.get((first + i) % front.size()) + "\"");
        }
        return category + "\"seatIds\":[" + String.join(",", ids) + "]}";
    }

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

    // The first event is the order's status at the time of connecting; the check waits for it.
    private final SseMessageCheck firstStatus = sse.checkMessage("first status")
            .check(jsonPath("$.data.status").saveAs("status"));

    private final ChainBuilder openOrderStream = doIf(session -> PUSH && session.contains("orderId")).then(
            exec(sse("order stream").sseName("order")
                    .get("/orders/#{orderId}/stream")
                    .header("Authorization", "#{auth}")
                    .header("Accept", "text/event-stream")
                    .await(30).on(firstStatus))
                    .exec(session -> session.set("streaming", !session.isFailed()).markAsSucceeded()));

    private final ChainBuilder closeOrderStream = doIf(TicketRushSimulation::streaming).then(
            exec(sse("order stream close").sseName("order").close()));

    private static boolean streaming(Session session) {
        return session.contains("streaming") && session.getBoolean("streaming");
    }

    private static Session latestStatus(List<SseInboundMessage> messages, Session session) {
        for (SseInboundMessage message : messages) {
            Matcher status = STREAM_STATUS.matcher(message.message());
            if (status.find()) {
                session = session.set("status", status.group(1));
            }
        }
        return session;
    }

    /** Waits on the stream if the buyer holds one. Whoever is still waiting after that, or holds none, polls. */
    private ChainBuilder waitWhile(Set<String> statuses) {
        return doIf(TicketRushSimulation::streaming).then(
                exec(session -> session.set("waitUntil", System.currentTimeMillis() + POLL.toMillis() * MAX_POLLS))
                        .exec(asLongAs(session -> statuses.contains(session.getString("status"))
                                && System.currentTimeMillis() < session.getLong("waitUntil"))
                                .on(pause(STREAM_LOOK).exec(
                                        sse.processUnmatchedMessages("order", TicketRushSimulation::latestStatus)))))
                .exec(pollWhile(statuses));
    }

    private HttpRequestActionBuilder placeOrder(boolean withToken) {
        HttpRequestActionBuilder request = http("place order")
                .post("/orders")
                .header("Authorization", "#{auth}")
                .header("Idempotency-Key", "#{key}")
                .body(StringBody(RESERVED ? "#{seatOrder}"
                        : "{\"categoryId\":\"" + CATEGORY_ID + "\",\"quantity\":#{quantity}}"));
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
                        .exec(openOrderStream)
                        .exec(waitWhile(WAITING_FOR_TICKETS)))
                .exec(noteFrom("firstOutcome", "status"));
    }

    private final ChainBuilder payAndFollow = doIf(session -> "HELD".equals(session.getString("status"))).then(
            group("pay to final result").on(
                    exec(http("pay")
                            .post("/orders/#{orderId}/pay")
                            .header("Authorization", "#{auth}")
                            .body(StringBody("{\"paymentMethod\":\"#{paymentMethod}\"}"))
                            .check(status().is(202), jsonPath("$.status").saveAs("status")))
                            .exec(waitWhile(WAITING_FOR_PAYMENT))));

    private final SseMessageCheck firstPlace = sse.checkMessage("first place")
            .check(jsonPath("$.data.status").saveAs("queue"),
                    jsonPath("$.data.admissionToken").optional().saveAs("token"));

    private static Session latestPlace(List<SseInboundMessage> messages, Session session) {
        for (SseInboundMessage message : messages) {
            Matcher status = STREAM_STATUS.matcher(message.message());
            if (status.find()) {
                session = session.set("queue", status.group(1));
            }
            Matcher token = STREAM_TOKEN.matcher(message.message());
            if (token.find()) {
                session = session.set("token", token.group(1));
            }
        }
        return session;
    }

    /**
     * With push, waits in the queue on the stream. What is left to wait after it, if anything, is polled. Gatling keeps
     * an open stream in the session under its sseName, so that name differs from the "queue" the status is saved as.
     */
    private final ChainBuilder waitOnQueueStream = doIf(session -> PUSH && IN_QUEUE.contains(session.getString("queue")))
            .then(exec(sse("queue stream").sseName("queueEvents")
                    .get("/events/" + TARGET.eventId() + "/queue/me/stream")
                    .header("Authorization", "#{auth}")
                    .header("Accept", "text/event-stream")
                    .await(30).on(firstPlace))
                    // A refused stream is counted as failed; the buyer then polls.
                    .exec(session -> session.set("queueStreaming", !session.isFailed()).markAsSucceeded())
                    .doIf(session -> session.getBoolean("queueStreaming")).then(
                            exec(session -> session.set("waitUntil",
                                    System.currentTimeMillis() + POLL.toMillis() * MAX_QUEUE_POLLS))
                                    .exec(asLongAs(session -> IN_QUEUE.contains(session.getString("queue"))
                                            && System.currentTimeMillis() < session.getLong("waitUntil"))
                                            .on(pause(STREAM_LOOK).exec(sse.processUnmatchedMessages("queueEvents",
                                                    TicketRushSimulation::latestPlace))))
                                    .exec(sse("queue stream close").sseName("queueEvents").close())));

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
                    .exec(waitOnQueueStream)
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
                                    .then(orderToHeldOrSoldOut(true).exec(payAndFollow).exec(closeOrderStream)))
                            : orderToHeldOrSoldOut(false).exec(payAndFollow).exec(closeOrderStream)))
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
                details(all, "pay to final result", "pay").failedRequests().percent().lt(1.0)));
        // An assertion on a request that was never sent fails the run, and with push no order is read unless a stream
        // gave nothing.
        if (PUSH) {
            assertions.add(details(all, "order to held or sold out", "order stream").failedRequests().percent().lt(1.0));
        } else {
            assertions.add(details(all, "order to held or sold out", "read order").failedRequests().percent().lt(1.0));
            assertions.add(details(all, "pay to final result", "read order").failedRequests().percent().lt(1.0));
        }
        if (WAITING_ROOM) {
            assertions.add(details(all, "queue wait", "join queue").failedRequests().percent().lt(1.0));
            assertions.add(details(all, "queue wait", PUSH ? "queue stream" : "queue status")
                    .failedRequests().percent().lt(1.0));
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
            // A layout whose last row may be short, so a reserved run has exactly TICKETS seats too.
            String kind = RESERVED
                    ? ",\"layout\":{\"rows\":" + (TICKETS + SEATS_PER_ROW - 1) / SEATS_PER_ROW + ",\"seatsPerRow\":"
                            + SEATS_PER_ROW + "}"
                    : "";
            String categoryId = field(post(client, INVENTORY + "/admin/events/" + eventId + "/categories",
                    "{\"name\":\"general\",\"total\":" + TICKETS + ",\"price\":150000" + kind + "}", 201), "id");
            List<String> frontSeats = RESERVED ? frontSeats(client, eventId, categoryId) : List.of();
            if (WAITING_ROOM) {
                post(client, MANAGEMENT + "/actuator/waitingroom/" + eventId, roomSettings(), 200);
            }
            // run.sh passes an absolute path: the forked JVM does not start in the module directory.
            Path runFile = Path.of(System.getProperty("runFile", "target/load-run.properties")).toAbsolutePath();
            Files.createDirectories(runFile.getParent());
            Files.writeString(runFile, "category=" + categoryId + "\nevent=" + eventId + "\ntotal=" + TICKETS
                    + "\nbuyers=" + BUYERS + "\nrampSeconds=" + RAMP_SECONDS + "\nwaitingRoom=" + WAITING_ROOM
                    + "\nadmitRate=" + ADMIT_RATE + "\nopensAtDelay=" + OPENS_AT_DELAY + "\nadaptive=" + ADAPTIVE
                    + "\nreserved=" + RESERVED + "\n");
            return new Target(eventId, categoryId, frontSeats);
        } catch (IOException e) {
            throw new IllegalStateException("Could not create the category for the load test", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** The ids of the first seats of the map, which lists row A first. */
    private static List<String> frontSeats(HttpClient client, String eventId, String categoryId)
            throws IOException, InterruptedException {
        String url = INVENTORY + "/events/" + eventId + "/categories/" + categoryId + "/seats";
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        List<String> ids = Pattern.compile("\"id\"\\s*:\\s*\"([^\"]+)\"").matcher(response.body()).results()
                .map(match -> match.group(1)).limit(FRONT_SEATS).toList();
        if (response.statusCode() != 200 || ids.isEmpty()) {
            throw new IllegalStateException("GET " + url + " answered " + response.statusCode() + ": " + response.body());
        }
        return ids;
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
