package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

final class Consistency {

    private static final Duration SETTLE_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration POLL = Duration.ofMillis(500);

    /**
     * Order counts the moment nothing was PENDING any more, final order counts, and the tickets that were
     * ever granted (every hold that was not rejected).
     */
    record Outcome(Map<String, Long> afterAccepted, Map<String, Long> settled, long grantedQuantity) {
    }

    private Consistency() {
    }

    static Outcome assertSettledAndConsistent(UUID categoryId, int total, int ordersSent) {
        Map<String, Long> afterAccepted = new HashMap<>();

        // An assertion thrown inside the condition ends the wait, so a broken invariant is never retried away.
        await().atMost(SETTLE_TIMEOUT).pollInterval(POLL).until(() -> {
            assertCountersAdd(categoryId, total);
            Map<String, Long> counts = Db.orderCountsByStatus(categoryId);
            boolean noPending = counts.getOrDefault("PENDING", 0L) == 0;
            if (noPending) {
                afterAccepted.putAll(counts);
            }
            return noPending;
        });

        await().atMost(SETTLE_TIMEOUT).pollInterval(POLL).until(() -> {
            assertCountersAdd(categoryId, total);
            Map<String, Long> counts = Db.orderCountsByStatus(categoryId);
            return counts.getOrDefault("PENDING", 0L) == 0 && counts.getOrDefault("HELD", 0L) == 0;
        });

        Db.Counters counters = Db.counters(categoryId);
        assertThat(counters.available()).as("available tickets once every hold is over").isEqualTo(total);

        List<Db.OrderRow> orders = Db.orders(categoryId);
        assertThat(orders).as("orders created for the category").hasSize(ordersSent);
        assertThat(Db.distinctBuyerKeyPairs(categoryId)).as("distinct (buyer, key) pairs among the orders")
                .isEqualTo(ordersSent);

        Map<UUID, Db.HoldRow> holdsByOrder = Db.holds(categoryId).stream()
                .collect(Collectors.toMap(Db.HoldRow::orderId, hold -> hold));
        long withHold = 0;
        for (Db.OrderRow order : orders) {
            Db.HoldRow hold = holdsByOrder.get(order.id());
            switch (order.status()) {
                case "SOLD_OUT" -> assertHold(order, hold, "REJECTED");
                case "EXPIRED" -> assertHold(order, hold, "EXPIRED");
                case "FAILED" -> {
                    assertThat(hold).as("hold of FAILED order %s", order.id()).isNull();
                    assertThat(Db.holdOfOrder(order.id())).as("hold of FAILED order %s in any category", order.id())
                            .isEmpty();
                }
                default -> throw new AssertionError("Order " + order.id() + " ended as " + order.status());
            }
            if (hold != null) {
                withHold++;
            }
        }
        assertThat(holdsByOrder).as("holds in the category, one per order that was not FAILED")
                .hasSize((int) withHold);

        long granted = holdsByOrder.values().stream()
                .filter(hold -> !hold.status().equals("REJECTED"))
                .mapToLong(Db.HoldRow::quantity)
                .sum();
        return new Outcome(afterAccepted, Db.orderCountsByStatus(categoryId), granted);
    }

    // One query, so held and available come from the same snapshot.
    private static void assertCountersAdd(UUID categoryId, int total) {
        Db.Counters counters = Db.counters(categoryId);
        assertThat(counters.held()).as("tickets held, total %d: %s", total, counters).isLessThanOrEqualTo(total);
        assertThat(counters.available() + counters.held() + counters.confirmed())
                .as("available + held + confirmed, total %d: %s", total, counters).isEqualTo(total);
    }

    private static void assertHold(Db.OrderRow order, Db.HoldRow hold, String expectedStatus) {
        assertThat(hold).as("hold of %s order %s", order.status(), order.id()).isNotNull();
        assertThat(hold.status()).as("hold status of %s order %s", order.status(), order.id()).isEqualTo(expectedStatus);
        assertThat(hold.quantity()).as("hold quantity of order %s", order.id()).isEqualTo(order.quantity());
    }
}
