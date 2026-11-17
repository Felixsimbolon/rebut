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
import io.gatling.javaapi.core.Simulation;
import io.gatling.javaapi.http.HttpProtocolBuilder;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
 * Buyers go through the gateway (-DgatewayUrl); the category is created on Inventory directly (-DinventoryUrl).
 * With -Dbots=10 that many bots, each with its own buyer id, send POST /orders with a new key in a loop for
 * -DbotSeconds seconds from the start of the rush, for the category the buyers are after.
 */
public class TicketRushSimulation extends Simulation {

    private static final int BUYERS = Integer.getInteger("buyers", 1000);
    private static final int TICKETS = Integer.getInteger("tickets", 200);
    private static final int RAMP_SECONDS = Integer.getInteger("rampSeconds", 10);
    private static final String INVENTORY = System.getProperty("inventoryUrl", "http://localhost:8081");
    private static final String GATEWAY = System.getProperty("gatewayUrl", "http://gateway:8080");
    private static final int BOTS = Integer.getInteger("bots", 0);
    private static final int BOT_SECONDS = Integer.getInteger("botSeconds", 20);

    /** About how often a status page refreshes; faster polling turns the test into a read benchmark. */
    private static final Duration POLL = Duration.ofSeconds(1);
    /** With POLL this gives an order four minutes to settle before the buyer gives up. */
    private static final int MAX_POLLS = 240;

    private static final Set<String> WAITING_FOR_TICKETS = Set.of("PENDING");
    private static final Set<String> WAITING_FOR_PAYMENT =
            Set.of("HELD", "PAYING", "PAYMENT_CHECKING", "CONFIRMING", "REFUND_PENDING");

    private static final String CATEGORY_ID = createCategory();

    private final HttpProtocolBuilder protocol = http.baseUrl(GATEWAY)
            .contentTypeHeader("application/json")
            .acceptHeader("application/json")
            .shareConnections();

    private final Iterator<Map<String, Object>> buyers = Stream.generate((Supplier<Map<String, Object>>) () -> Map.of(
            "buyer", "buyer-" + UUID.randomUUID(),
            "key", UUID.randomUUID().toString(),
            "quantity", ThreadLocalRandom.current().nextInt(1, 5),
            "paymentMethod", paymentMethod())).iterator();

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

    private final ChainBuilder readOrder = exec(http("read order")
            .get("/orders/#{orderId}")
            .header("X-Buyer-Id", "#{buyer}")
            .check(status().is(200), jsonPath("$.status").saveAs("status")));

    private ChainBuilder pollWhile(Set<String> statuses) {
        return exec(session -> session.set("polls", 0))
                .exec(asLongAs(session -> statuses.contains(session.getString("status"))
                        && session.getInt("polls") < MAX_POLLS)
                        .on(pause(POLL)
                                .exec(readOrder)
                                .exec(session -> session.set("polls", session.getInt("polls") + 1))));
    }

    // The group durations are the buyer's waiting times: request to held or sold out, and pay to final result.
    private final ScenarioBuilder rush = scenario("ticket rush")
            .feed(buyers)
            .exec(group("order to held or sold out").on(
                    exec(http("place order")
                            .post("/orders")
                            .header("X-Buyer-Id", "#{buyer}")
                            .header("Idempotency-Key", "#{key}")
                            .body(StringBody("{\"categoryId\":\"" + CATEGORY_ID + "\",\"quantity\":#{quantity}}"))
                            .check(status().is(202), jsonPath("$.orderId").saveAs("orderId"),
                                    jsonPath("$.status").saveAs("status")))
                            .exitHereIfFailed()
                            .exec(pollWhile(WAITING_FOR_TICKETS))))
            .exec(doIf(session -> "HELD".equals(session.getString("status"))).then(
                    group("pay to final result").on(
                            exec(http("pay")
                                    .post("/orders/#{orderId}/pay")
                                    .header("X-Buyer-Id", "#{buyer}")
                                    .body(StringBody("{\"paymentMethod\":\"#{paymentMethod}\"}"))
                                    .check(status().is(202), jsonPath("$.status").saveAs("status")))
                                    .exec(pollWhile(WAITING_FOR_PAYMENT)))));

    private final Iterator<Map<String, Object>> botIds = Stream.iterate(0, n -> n + 1)
            .<Map<String, Object>>map(n -> Map.of("bot", "bot-" + n + "-" + UUID.randomUUID())).iterator();

    // A 429 is a failed check on purpose: the report then counts bot requests (total), accepted orders (OK) and
    // refused ones (KO) under their own request name and error message, apart from the buyers'.
    private final ScenarioBuilder bots = scenario("bots")
            .feed(botIds)
            .exec(during(Duration.ofSeconds(BOT_SECONDS)).on(
                    exec(session -> session.set("botKey", UUID.randomUUID().toString()))
                            .exec(http("bot place order")
                                    .post("/orders")
                                    .header("X-Buyer-Id", "#{bot}")
                                    .header("Idempotency-Key", "#{botKey}")
                                    .body(StringBody("{\"categoryId\":\"" + CATEGORY_ID + "\",\"quantity\":1}"))
                                    .check(status().is(202).name("bot order accepted")))));

    {
        List<PopulationBuilder> populations = new ArrayList<>();
        populations.add(rush.injectOpen(rampUsers(BUYERS).during(Duration.ofSeconds(RAMP_SECONDS))));
        if (BOTS > 0) {
            populations.add(bots.injectOpen(atOnceUsers(BOTS)));
        }
        // With bots the bots' own 429s must not fail the run, so the limit applies to the buyers' requests only.
        List<Assertion> assertions = BOTS == 0
                ? List.of(global().failedRequests().percent().lt(1.0))
                : List.of(
                        details("order to held or sold out", "place order").failedRequests().percent().lt(1.0),
                        details("order to held or sold out", "read order").failedRequests().percent().lt(1.0),
                        details("pay to final result", "pay").failedRequests().percent().lt(1.0),
                        details("pay to final result", "read order").failedRequests().percent().lt(1.0));
        setUp(populations).protocols(protocol).assertions(assertions);
    }

    /** Creates the category to fight over and writes its id where the consistency check finds it. */
    private static String createCategory() {
        try {
            HttpClient client = HttpClient.newHttpClient();
            String eventId = field(post(client, INVENTORY + "/admin/events",
                    "{\"name\":\"load-" + UUID.randomUUID() + "\"}"), "id");
            String categoryId = field(post(client, INVENTORY + "/admin/events/" + eventId + "/categories",
                    "{\"name\":\"general\",\"total\":" + TICKETS + ",\"price\":150000}"), "id");
            // run.sh passes an absolute path: the forked JVM does not start in the module directory.
            Path runFile = Path.of(System.getProperty("runFile", "target/load-run.properties")).toAbsolutePath();
            Files.createDirectories(runFile.getParent());
            Files.writeString(runFile,
                    "category=" + categoryId + "\ntotal=" + TICKETS + "\nbuyers=" + BUYERS + "\nrampSeconds=" + RAMP_SECONDS + "\n");
            return categoryId;
        } catch (IOException e) {
            throw new IllegalStateException("Could not create the category for the load test", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String post(HttpClient client, String url, String json) throws IOException, InterruptedException {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 201) {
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
