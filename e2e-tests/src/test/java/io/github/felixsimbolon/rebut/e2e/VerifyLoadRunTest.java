package io.github.felixsimbolon.rebut.e2e;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Runs the shared consistency check on the category a load test just used:
 * -Dload.category=<id> -Dload.total=<tickets>. A fast run that breaks a promise is a failed run.
 */
@EnabledIfSystemProperty(named = "load.category", matches = ".+")
class VerifyLoadRunTest extends E2eTest {

    @Test
    void loadRunKeptEveryPromise() {
        UUID category = UUID.fromString(System.getProperty("load.category"));
        int total = Integer.parseInt(System.getProperty("load.total"));
        int orders = Db.orders(category).size();

        long start = System.nanoTime();
        Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(category, total, orders);
        long settleSeconds = Duration.ofNanos(System.nanoTime() - start).toSeconds();

        summary("load run", "total=" + total + " orders=" + orders + " settledAfter=" + settleSeconds
                + "s settledAtEpoch=" + java.time.Instant.now().getEpochSecond()
                + " settled=" + sorted(outcome.settled()) + " refusals=" + refusalsFor(category)
                + " bank=" + bankCountsFor(category));
    }

    /** How many FAILED orders there are of each reason; a run over numbered seats has some. */
    private static java.util.Map<String, Long> refusalsFor(UUID category) {
        java.util.Map<String, Long> counts = new java.util.TreeMap<>();
        for (Db.OrderRow order : Db.orders(category)) {
            if (order.failureReason() != null) {
                counts.merge(order.failureReason(), 1L, Long::sum);
            }
        }
        return counts;
    }

    private static java.util.Map<String, Long> bankCountsFor(UUID category) {
        java.util.Map<String, String> bank = Api.bankCharges();
        java.util.Map<String, Long> counts = new java.util.TreeMap<>();
        for (Db.OrderRow order : Db.orders(category)) {
            String status = bank.get(order.id().toString());
            if (status != null) {
                counts.merge(status, 1L, Long::sum);
            }
        }
        return counts;
    }
}
