package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.JsonNode;

/**
 * One order, placed and paid with a known trace id, shows up in Tempo as one trace with spans from every service on
 * its way. Runs only against a stack started with docker-compose.tracing.yml as well as the e2e override, and with
 * -Dtracing=true; Tempo's HTTP API is read from -Dtracing.tempoUrl (default http://localhost:3200).
 */
@EnabledIfSystemProperty(named = "tracing", matches = "true")
class TracingTest extends E2eTest {

    private static final String TEMPO = System.getProperty("tracing.tempoUrl", "http://localhost:3200");
    private static final SecureRandom RANDOM = new SecureRandom();

    @BeforeAll
    static void restOfTheStackIsUp() {
        Stack.awaitHealthy(Stack.PAYMENT);
        Stack.awaitHealthy(Stack.NOTIFICATION);
        Stack.awaitHealthy(Stack.BANK);
        await().atMost(Duration.ofSeconds(120)).pollInterval(Duration.ofSeconds(2)).until(() -> get("/ready").statusCode() == 200);
    }

    @Test
    void anOrderPlacedAndPaidIsOneTraceThroughEveryService() {
        String traceId = randomHex(16);
        String traceparent = "00-" + traceId + "-" + randomHex(8) + "-01";
        String buyer = "buyer-" + UUID.randomUUID();
        Api.Category category = Api.createCategory(5);

        UUID orderId = Api.placeOrderInTrace(buyer, "key-" + UUID.randomUUID(), category.categoryId(), 1, traceparent);
        Api.awaitOrderStatus(orderId, buyer, "HELD", Duration.ofSeconds(30));
        Api.payInTrace(orderId, buyer, "tok_ok", traceparent);
        Api.awaitOrderStatus(orderId, buyer, "CONFIRMED", Duration.ofSeconds(30));

        Set<String> expected = Set.of("gateway", "order-service", "inventory-service", "payment-service", "fake-bank",
                "notification-service");
        Set<String> services = new TreeSet<>();
        Set<String> spanNames = new TreeSet<>();
        // Spans are sent in batches and Tempo takes a moment to make them readable.
        await().atMost(Duration.ofSeconds(90)).pollInterval(Duration.ofSeconds(2)).untilAsserted(() -> {
            services.clear();
            spanNames.clear();
            HttpResponse<String> response = get("/api/traces/" + traceId);
            assertThat(response.statusCode()).as("Tempo's answer for trace %s", traceId).isEqualTo(200);
            JsonNode trace = Api.JSON.readTree(response.body());
            collect(trace, services, spanNames);
            assertThat(services).as("services with spans in trace %s", traceId).containsAll(expected);
        });

        assertThat(spanNames).contains("bank charge", "inventory.commands process", "inventory.events process",
                "payment.commands process", "payment.events process", "notification.jobs process");
        summary("tracing", "trace " + traceId + " has spans from " + services);
    }

    private static HttpResponse<String> get(String path) {
        try {
            return Api.http().send(HttpRequest.newBuilder(URI.create(TEMPO + path)).timeout(Duration.ofSeconds(10)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new AssertionError("Could not reach Tempo at " + TEMPO + path, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while reading Tempo", e);
        }
    }

    /** Reads service.name resource attributes and span names out of Tempo's trace JSON, whichever envelope it uses. */
    private static void collect(JsonNode node, Set<String> services, Set<String> spanNames) {
        if (node.isObject()) {
            if ("service.name".equals(node.path("key").asString())) {
                services.add(node.path("value").path("stringValue").asString());
            }
            if (node.has("spanId") && node.has("name")) {
                spanNames.add(node.path("name").asString());
            }
        }
        for (JsonNode child : node) {
            collect(child, services, spanNames);
        }
    }

    private static String randomHex(int bytes) {
        byte[] value = new byte[bytes];
        RANDOM.nextBytes(value);
        value[0] |= 1;
        return HexFormat.of().formatHex(value);
    }
}
