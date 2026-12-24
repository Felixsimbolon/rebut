package io.github.felixsimbolon.rebut.load;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.asLongAs;
import static io.gatling.javaapi.core.CoreDsl.doIf;
import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.global;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.core.CoreDsl.pause;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.Assertion;
import io.gatling.javaapi.core.ChainBuilder;
import io.gatling.javaapi.core.OpenInjectionStep;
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
 * What the load, stress and soak simulations have in common: every virtual user is one buyer who reads the
 * catalogue, orders, polls the order, pays and polls to the final status, against stock that is large enough for
 * the whole run. The subclasses differ only in how fast users arrive.
 *
 * Unlike {@link TicketRushSimulation}, nobody is meant to be turned away: a sold-out answer here means the seeded
 * stock was too small for the run and counts as a failure.
 *
 * Properties shared by all three (see load-tests/SCENARIOS.md):
 * -DgatewayUrl, -DinventoryUrl, -Dtickets (default: sized from the expected number of users), and the thresholds
 * -Dp95Ms, -Dp99Ms, -DmaxErrorPercent.
 */
abstract class UserJourneySimulation extends Simulation {

    private static final String INVENTORY = System.getProperty("inventoryUrl", "http://localhost:8081");
    private static final String GATEWAY = System.getProperty("gatewayUrl", "http://gateway:8080");

    // TODO: no performance target has been decided. These defaults are deliberately loose so a run only fails when
    // something is badly wrong; they are placeholders and must be replaced with agreed targets.
    private static final double P95_MS = Double.parseDouble(System.getProperty("p95Ms", "10000"));
    private static final double P99_MS = Double.parseDouble(System.getProperty("p99Ms", "20000"));
    private static final double MAX_ERROR_PERCENT = Double.parseDouble(System.getProperty("maxErrorPercent", "5"));

    /** Quantity per order is 1 or 2, so this is the most one user can take. */
    private static final int MAX_QUANTITY = 2;
    /** Extra stock on top of the worst case, for users that arrive a little above the planned rate. */
    private static final double STOCK_MARGIN = 1.25;
    private static final int CATEGORIES = 2;

    private static final Duration POLL = Duration.ofSeconds(1);
    /** With POLL this gives an order four minutes to settle before the user gives up. */
    private static final int MAX_POLLS = 240;
    private static final Set<String> WAITING_FOR_TICKETS = Set.of("PENDING");
    private static final Set<String> WAITING_FOR_PAYMENT =
            Set.of("HELD", "PAYING", "PAYMENT_CHECKING", "CONFIRMING", "REFUND_PENDING");

    // Set in before(), read when requests are built, because the ids exist only after the seeding call.
    private static volatile String eventId;
    private static volatile List<String> categoryIds = List.of();

    private int tickets;
    private String name;

    private final HttpProtocolBuilder protocol = http.baseUrl(GATEWAY)
            .contentTypeHeader("application/json")
            .acceptHeader("application/json")
            .shareConnections();

    private final Iterator<Map<String, Object>> users = Stream.generate((Supplier<Map<String, Object>>) () -> Map.of(
            "auth", TestTokens.bearer("buyer-" + UUID.randomUUID()),
            "address", TestTokens.address(),
            "key", UUID.randomUUID().toString(),
            "quantity", ThreadLocalRandom.current().nextInt(1, MAX_QUANTITY + 1))).iterator();

    private final ChainBuilder browse = exec(http("list events")
            .get("/events")
            .header("X-Forwarded-For", "#{address}")
            .check(status().is(200)))
            .pause(Duration.ofMillis(200), Duration.ofSeconds(1))
            .exec(http("list categories")
                    .get(session -> "/events/" + eventId + "/categories")
                    .header("X-Forwarded-For", "#{address}")
                    .check(status().is(200)));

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

    // Anything but 202 fails the request, a 409 sold out included: the stock was sized so that it cannot run out.
    private final ChainBuilder placeOrder = exec(session -> session.set("categoryId",
            categoryIds.get(ThreadLocalRandom.current().nextInt(categoryIds.size()))))
            .exec(http("place order")
                    .post("/orders")
                    .header("Authorization", "#{auth}")
                    .header("Idempotency-Key", "#{key}")
                    .body(StringBody("{\"categoryId\":\"#{categoryId}\",\"quantity\":#{quantity}}"))
                    .check(status().is(202), jsonPath("$.orderId").saveAs("orderId"),
                            jsonPath("$.status").saveAs("status")))
            .exitHereIfFailed()
            .exec(pollWhile(WAITING_FOR_TICKETS));

    // tok_ok only: a declined or hanging payment is a test of the payment path, not of capacity.
    private final ChainBuilder pay = doIf(session -> "HELD".equals(session.getString("status"))).then(
            exec(http("pay")
                    .post("/orders/#{orderId}/pay")
                    .header("Authorization", "#{auth}")
                    .body(StringBody("{\"paymentMethod\":\"tok_ok\"}"))
                    .check(status().is(202), jsonPath("$.status").saveAs("status")))
                    .exitHereIfFailed()
                    .exec(pollWhile(WAITING_FOR_PAYMENT)));

    private final ScenarioBuilder journey = scenario("buyer journey")
            .feed(users)
            .exec(browse)
            .exec(placeOrder)
            .exec(pay);

    /**
     * Called once from a subclass initializer. {@code expectedUsers} sizes the stock; the steps are the arrival profile.
     */
    protected final void plan(String scenarioName, double expectedUsers, OpenInjectionStep... steps) {
        this.name = scenarioName;
        this.tickets = Integer.getInteger("tickets",
                (int) Math.ceil(expectedUsers * MAX_QUANTITY * STOCK_MARGIN) + 100);
        setUp(journey.injectOpen(steps)).protocols(protocol).assertions(thresholds());
    }

    /** Seeding happens here and not in a separate script so one command is enough and the ids never go stale. */
    @Override
    public void before() {
        int perCategory = tickets / CATEGORIES + 1;
        System.out.println("[" + name + "] seeding an event with " + CATEGORIES + " categories of " + perCategory + " tickets each");
        try {
            HttpClient client = HttpClient.newHttpClient();
            eventId = field(post(client, INVENTORY + "/admin/events",
                    "{\"name\":\"" + name + "-" + UUID.randomUUID() + "\"}"), "id");
            String[] ids = new String[CATEGORIES];
            for (int i = 0; i < CATEGORIES; i++) {
                ids[i] = field(post(client, INVENTORY + "/admin/events/" + eventId + "/categories",
                        "{\"name\":\"cat-" + i + "\",\"total\":" + perCategory + ",\"price\":150000}"), "id");
            }
            categoryIds = List.of(ids);
            // The simulation does not read this file back; it tells the person which event to look for afterwards.
            Path runFile = Path.of(System.getProperty("runFile", "target/" + name + "-run.properties")).toAbsolutePath();
            Files.createDirectories(runFile.getParent());
            Files.writeString(runFile, "event=" + eventId + "\ncategories=" + String.join(",", categoryIds)
                    + "\nticketsPerCategory=" + perCategory + "\n");
        } catch (IOException e) {
            throw new IllegalStateException("Could not seed the event for the " + name + " test", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static List<Assertion> thresholds() {
        return List.of(
                global().responseTime().percentile(95.0).lt((int) P95_MS),
                global().responseTime().percentile(99.0).lt((int) P99_MS),
                global().failedRequests().percent().lt(MAX_ERROR_PERCENT));
    }

    protected static double doubleProperty(String key, double fallback) {
        return Double.parseDouble(System.getProperty(key, Double.toString(fallback)));
    }

    protected static Duration seconds(String key, int fallback) {
        return Duration.ofSeconds(Integer.getInteger(key, fallback));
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
