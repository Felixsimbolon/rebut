package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

final class Consistency {

    /** Longer after a load test, where thousands of orders have to drain: -De2e.settleSeconds=600. */
    private static final Duration SETTLE_TIMEOUT = Duration.ofSeconds(Long.getLong("e2e.settleSeconds", 180));
    private static final Duration POLL = Duration.ofMillis(500);

    /** Statuses an order passes through on its way to a final one. */
    private static final Set<String> IN_FLIGHT =
            Set.of("PENDING", "HELD", "PAYING", "PAYMENT_CHECKING", "CONFIRMING", "REFUND_PENDING");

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
            Map<UUID, String> payments = Db.paymentStatuses();
            return Db.orders(categoryId).stream().allMatch(order -> settled(order.status(), payments.get(order.id())));
        });

        Db.Counters counters = Db.counters(categoryId);
        assertThat(counters.held()).as("tickets still held once everything settled").isZero();
        assertThat(counters.available()).as("available tickets once everything settled")
                .isEqualTo(total - counters.confirmed());

        List<Db.OrderRow> orders = Db.orders(categoryId);
        assertThat(orders).as("orders created for the category").hasSize(ordersSent);
        assertThat(Db.distinctBuyerKeyPairs(categoryId)).as("distinct (buyer, key) pairs among the orders")
                .isEqualTo(ordersSent);

        Map<UUID, Db.HoldRow> holdsByOrder = Db.holds(categoryId).stream()
                .collect(Collectors.toMap(Db.HoldRow::orderId, hold -> hold));
        Map<String, String> bank = Api.bankCharges();
        long withHold = 0;
        for (Db.OrderRow order : orders) {
            Db.HoldRow hold = holdsByOrder.get(order.id());
            String charge = bank.get(order.id().toString());
            switch (order.status()) {
                case "SOLD_OUT" -> assertHold(order, hold, "REJECTED");
                case "FAILED" -> {
                    assertThat(hold).as("hold of FAILED order %s", order.id()).isNull();
                    assertThat(Db.holdOfOrder(order.id())).as("hold of FAILED order %s in any category", order.id())
                            .isEmpty();
                }
                case "CONFIRMED" -> assertHold(order, hold, "CONFIRMED");
                case "EXPIRED", "PAYMENT_FAILED", "REFUNDED" -> assertHold(order, hold, "EXPIRED", "RELEASED");
                default -> throw new AssertionError("Order " + order.id() + " ended as " + order.status());
            }
            assertMoney(order, charge);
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

    /**
     * An order can look final while its payment's result is still travelling: EXPIRED with a payment that
     * just succeeded is on its way to a refund. So the order and its payment have to agree.
     */
    private static boolean settled(String order, String payment) {
        if (IN_FLIGHT.contains(order)) {
            return false;
        }
        if (payment == null) {
            return true;
        }
        return switch (payment) {
            case "CHARGING", "UNKNOWN", "REFUND_PENDING" -> false;
            case "SUCCEEDED" -> order.equals("CONFIRMED");
            case "REFUNDED" -> order.equals("REFUNDED");
            default -> true;
        };
    }

    /** Promise 3: money stays with the bank only for an order that got its tickets. */
    private static void assertMoney(Db.OrderRow order, String charge) {
        switch (order.status()) {
            case "CONFIRMED" -> assertThat(charge).as("bank charge of CONFIRMED order %s", order.id()).isEqualTo("CHARGED");
            case "REFUNDED" -> assertThat(charge).as("bank charge of REFUNDED order %s", order.id()).isEqualTo("REFUNDED");
            default -> assertThat(charge).as("bank charge of %s order %s", order.status(), order.id())
                    .isIn(null, "DECLINED");
        }
    }

    // One query, so held and available come from the same snapshot.
    private static void assertCountersAdd(UUID categoryId, int total) {
        Db.Counters counters = Db.counters(categoryId);
        assertThat(counters.held()).as("tickets held, total %d: %s", total, counters).isLessThanOrEqualTo(total);
        assertThat(counters.available() + counters.held() + counters.confirmed())
                .as("available + held + confirmed, total %d: %s", total, counters).isEqualTo(total);
    }

    private static void assertHold(Db.OrderRow order, Db.HoldRow hold, String... expectedStatuses) {
        assertThat(hold).as("hold of %s order %s", order.status(), order.id()).isNotNull();
        assertThat(hold.status()).as("hold status of %s order %s", order.status(), order.id()).isIn((Object[]) expectedStatuses);
        assertThat(hold.quantity()).as("hold quantity of order %s", order.id()).isEqualTo(order.quantity());
    }
}
