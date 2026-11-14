package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class CrashTest extends E2eTest {

    @AfterEach
    void bothServicesRunning() {
        // A failed test may leave a service killed, and the next test must not inherit that.
        Stack.start("inventory-service");
        Stack.start("order-service");
        Stack.awaitHealthy(Stack.INVENTORY);
        Stack.awaitHealthy(Stack.ORDER);
    }

    @Test
    void inventoryKilledMidRushLosesNothing() throws InterruptedException {
        int total = 100;
        Api.Category category = Api.createCategory(total);

        List<Rush.Placed> placed;
        long downSeconds;
        try (Rush rush = new Rush(category.categoryId(), 300, 7)) {
            rush.release();
            downSeconds = killAndRestart("inventory-service", Stack.INVENTORY);
            placed = rush.awaitAll();
        }

        assertThat(distinctOrders(placed)).as("one order per buyer").isEqualTo(placed.size());
        Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(category.categoryId(), total, placed.size());
        summary("kill inventory", "total=" + total + " buyers=" + placed.size() + " downAndRecovered=" + downSeconds
                + "s afterAccepted=" + sorted(outcome.afterAccepted()) + " granted=" + outcome.grantedQuantity()
                + " settled=" + sorted(outcome.settled()));
    }

    @Test
    void orderKilledMidRushLosesAndDuplicatesNothing() throws InterruptedException {
        int total = 100;
        Api.Category category = Api.createCategory(total);

        List<Rush.Placed> placed;
        long downSeconds;
        try (Rush rush = new Rush(category.categoryId(), 300, 11)) {
            rush.release();
            downSeconds = killAndRestart("order-service", Stack.ORDER);
            placed = rush.awaitAll();
        }

        long distinctPairs = placed.stream().map(p -> p.buyerId() + "/" + p.key()).distinct().count();
        assertThat(distinctOrders(placed)).as("one order per buyer").isEqualTo(distinctPairs);
        Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(category.categoryId(), total, (int) distinctPairs);
        summary("kill order", "total=" + total + " buyers=" + placed.size() + " distinctBuyerKeyPairs=" + distinctPairs
                + " downAndRecovered=" + downSeconds + "s afterAccepted=" + sorted(outcome.afterAccepted())
                + " granted=" + outcome.grantedQuantity() + " settled=" + sorted(outcome.settled()));
    }

    // SIGKILL, so the service gets no chance to finish what it was doing.
    private static long killAndRestart(String service, String baseUrl) throws InterruptedException {
        Thread.sleep(Duration.ofSeconds(1));
        long start = System.nanoTime();
        Stack.kill(service);
        Thread.sleep(Duration.ofSeconds(5));
        Stack.start(service);
        Stack.awaitHealthy(baseUrl);
        return Duration.ofNanos(System.nanoTime() - start).toSeconds();
    }

    private static long distinctOrders(List<Rush.Placed> placed) {
        return placed.stream().map(Rush.Placed::orderId).collect(Collectors.toSet()).size();
    }
}
