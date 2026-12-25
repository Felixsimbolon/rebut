package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.awaitility.core.ConditionTimeoutException;
import tools.jackson.databind.JsonNode;

final class Consistency {

    /** Longer after a load test, where thousands of orders have to drain: -De2e.settleSeconds=600. */
    private static final Duration SETTLE_TIMEOUT = Duration.ofSeconds(Long.getLong("e2e.settleSeconds", 180));
    /** How long Order's outbox, RabbitMQ and Notification may take after an order reached its final status. */
    private static final Duration NOTIFICATION_TIMEOUT = Duration.ofSeconds(Long.getLong("e2e.notificationSeconds", 90));
    private static final Duration POLL = Duration.ofMillis(500);
    /** Refusals of seats, each of which leaves a REJECTED hold behind. */
    private static final Set<String> SEATS_REFUSED = Set.of("SEATS_TAKEN", "NO_ADJACENT_SEATS");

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
            return Db.orders(categoryId).stream().allMatch(order -> settled(order.status(), payments.get(order.id())))
                    && Db.resales(categoryId).stream()
                            .allMatch(resale -> resaleSettled(resale.status(), payments.get(resale.id())));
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
                    if (SEATS_REFUSED.contains(order.failureReason())) {
                        assertHold(order, hold, "REJECTED");
                    } else {
                        assertThat(hold).as("hold of FAILED order %s", order.id()).isNull();
                        assertThat(Db.holdOfOrder(order.id())).as("hold of FAILED order %s in any category", order.id())
                                .isEmpty();
                    }
                }
                case "CONFIRMED" -> assertHold(order, hold, "CONFIRMED");
                case "EXPIRED", "PAYMENT_FAILED", "REFUNDED", "CANCELLED" -> assertHold(order, hold, "EXPIRED", "RELEASED");
                default -> throw new AssertionError("Order " + order.id() + " ended as " + order.status());
            }
            assertMoney(order, charge);
            if (hold != null) {
                withHold++;
            }
        }
        assertThat(holdsByOrder).as("holds in the category, one per order that was not FAILED")
                .hasSize((int) withHold);

        assertNotifications(orders);
        assertTickets(categoryId, orders);
        assertResales(categoryId);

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
            case "CHARGING", "CHARGE_DEFERRED", "UNKNOWN", "REFUND_PENDING" -> false;
            case "SUCCEEDED" -> order.equals("CONFIRMED");
            case "REFUNDED" -> order.equals("REFUNDED");
            default -> true;
        };
    }

    private static boolean resaleSettled(String purchase, String payment) {
        return switch (purchase) {
            case "COMPLETED", "PAYMENT_FAILED", "REFUNDED" -> true;
            // A payment still in flight can bring an expired purchase back to life, or start a refund.
            case "EXPIRED" -> payment == null || payment.equals("FAILED");
            default -> false;
        };
    }

    /**
     * A confirmed order has one ticket per unit and no other order has any. Every ticket has the owner its history
     * ends with, and is on sale exactly when it says LISTED, so never listed and on its way to someone at once.
     */
    private static void assertTickets(UUID categoryId, List<Db.OrderRow> orders) {
        List<Db.TicketRow> tickets = Db.tickets(categoryId);
        Map<UUID, Long> perOrder = tickets.stream()
                .collect(Collectors.groupingBy(Db.TicketRow::orderId, Collectors.counting()));
        for (Db.OrderRow order : orders) {
            long expected = order.status().equals("CONFIRMED") ? order.quantity() : 0;
            assertThat(perOrder.getOrDefault(order.id(), 0L)).as("tickets of %s order %s", order.status(), order.id())
                    .isEqualTo(expected);
        }
        for (Db.TicketRow ticket : tickets) {
            assertThat(ticket.owner()).as("owner and history of a ticket: %s", ticket).isEqualTo(ticket.lastOwner());
            assertThat(ticket.liveListings()).as("live listings of a ticket: %s", ticket)
                    .isEqualTo(ticket.status().equals("LISTED") ? 1 : 0);
        }
    }

    /**
     * The fourth promise: a seller is paid once for a ticket sold, and only after the buyer has it. And promise 3 for
     * resale buyers: their money stays only with a completed purchase, else it was never taken or went back.
     */
    private static void assertResales(UUID categoryId) {
        List<Db.ResaleRow> resales = Db.resales(categoryId);
        if (resales.isEmpty()) {
            return;
        }
        Map<String, String> bank = Api.bankCharges();
        Map<String, JsonNode> payouts = Api.bankPayouts();
        for (Db.ResaleRow resale : resales) {
            String charge = bank.get(resale.id().toString());
            JsonNode payout = payouts.get(resale.id().toString());
            if (resale.status().equals("COMPLETED")) {
                assertThat(charge).as("bank charge of completed resale %s", resale).isEqualTo("CHARGED");
                assertThat(resale.moves()).as("times the ticket moved for %s", resale).isEqualTo(1);
                assertThat(payout).as("payout of %s", resale).isNotNull();
                assertThat(payout.path("payee").asString()).isEqualTo(resale.seller());
                assertThat(payout.path("amount").asLong()).isEqualTo(resale.amount());
                assertThat(Db.movedBeforePayout(resale.id())).as("ticket moved before the payout of %s", resale).isTrue();
            } else {
                assertThat(charge).as("bank charge of resale %s", resale)
                        .isIn((Object[]) (resale.status().equals("REFUNDED") ? new String[] {"REFUNDED"}
                                : new String[] {null, "DECLINED"}));
                assertThat(resale.moves()).as("times the ticket moved for %s", resale).isZero();
                assertThat(payout).as("payout of %s", resale).isNull();
            }
        }
        assertResaleNotifications(resales);
    }

    private static void assertResaleNotifications(List<Db.ResaleRow> resales) {
        List<UUID> completed = resales.stream().filter(r -> r.status().equals("COMPLETED")).map(Db.ResaleRow::id).toList();
        if (completed.isEmpty()) {
            return;
        }
        await().atMost(NOTIFICATION_TIMEOUT).pollInterval(POLL).untilAsserted(() -> {
            Map<UUID, Set<String>> kinds = Db.notificationKinds(completed);
            for (UUID id : completed) {
                assertThat(kinds.get(id)).as("notifications of resale %s", id)
                        .containsExactlyInAnyOrder("RESALE_BOUGHT", "RESALE_SOLD");
            }
        });
    }

    /**
     * Notification kind each final status must have produced, from the transitions Order really makes
     * (Orders.NOTIFIED, queued in the same transaction as the status change). SOLD_OUT and FAILED notify nobody.
     */
    private static Optional<String> requiredNotification(String finalStatus) {
        return switch (finalStatus) {
            case "CONFIRMED", "PAYMENT_FAILED", "REFUNDED", "EXPIRED" -> Optional.of(finalStatus);
            default -> Optional.empty();
        };
    }

    /**
     * Every notified final status has exactly one row of its kind and no other order has one. A REFUNDED order
     * may also have an EXPIRED row: it has one when it went EXPIRED, then REFUND_PENDING (a payment that
     * succeeded after the hold ran out), and none when it went CONFIRMING, then REFUND_PENDING (the hold
     * expired while Inventory was asked to confirm). The final status cannot tell the two apart, so
     * EXPIRED is allowed but not required there. The (order, kind) key makes a second row of one kind impossible.
     */
    private static void assertNotifications(List<Db.OrderRow> orders) {
        List<UUID> ids = orders.stream().map(Db.OrderRow::id).toList();
        try {
            await().atMost(NOTIFICATION_TIMEOUT).pollInterval(POLL).until(() -> {
                Map<UUID, Set<String>> kinds = Db.notificationKinds(ids);
                return orders.stream().allMatch(order -> requiredNotification(order.status())
                        .map(kind -> kinds.getOrDefault(order.id(), Set.of()).contains(kind))
                        .orElse(true));
            });
        } catch (ConditionTimeoutException e) {
            // The assertions below name the order and the kind that never arrived.
        }
        Map<UUID, Set<String>> kinds = Db.notificationKinds(ids);
        for (Db.OrderRow order : orders) {
            Set<String> actual = kinds.getOrDefault(order.id(), Set.of());
            Set<String> required = requiredNotification(order.status()).map(Set::of).orElse(Set.of());
            Set<String> allowed = order.status().equals("REFUNDED") ? Set.of("REFUNDED", "EXPIRED") : required;
            assertThat(actual).as("notification kinds of %s order %s", order.status(), order.id())
                    .containsAll(required).isSubsetOf(allowed);
        }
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
        Db.seatState(categoryId).ifPresent(seats -> assertSeats(seats, total));
    }

    /** No seat is sold twice: each HELD or SOLD seat has one owner, and each owner has the seats it paid for. */
    private static void assertSeats(Db.SeatState seats, int total) {
        assertThat(seats.seats()).as("seat rows: %s", seats).isEqualTo(total);
        assertThat(seats.available() + seats.held() + seats.sold()).as("AVAILABLE + HELD + SOLD: %s", seats)
                .isEqualTo(total);
        assertThat(seats.unowned()).as("taken seats without their hold: %s", seats).isZero();
        assertThat(seats.shortHolds()).as("holds without all their seats: %s", seats).isZero();
    }

    private static void assertHold(Db.OrderRow order, Db.HoldRow hold, String... expectedStatuses) {
        assertThat(hold).as("hold of %s order %s", order.status(), order.id()).isNotNull();
        assertThat(hold.status()).as("hold status of %s order %s", order.status(), order.id()).isIn((Object[]) expectedStatuses);
        assertThat(hold.quantity()).as("hold quantity of order %s", order.id()).isEqualTo(order.quantity());
    }
}
