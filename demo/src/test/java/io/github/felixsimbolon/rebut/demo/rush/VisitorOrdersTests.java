package io.github.felixsimbolon.rebut.demo.rush;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.demo.Backend.CategoryView;
import io.github.felixsimbolon.rebut.demo.promise.Promises;
import io.github.felixsimbolon.rebut.demo.promise.Promises.Charges;
import io.github.felixsimbolon.rebut.demo.promise.Promises.Input;
import io.github.felixsimbolon.rebut.demo.promise.Promises.OrderView;
import io.github.felixsimbolon.rebut.demo.promise.Promises.Status;
import io.github.felixsimbolon.rebut.demo.rush.RushRun.CategoryRef;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The visitor's orders next to the simulated ones: kept apart in the counts, together in the three promises. */
class VisitorOrdersTests {

    private static final Duration HOLD = Duration.ofMinutes(10);
    private static final Duration MARGIN = Duration.ofSeconds(15);

    private static RushRun run() {
        return new RushRun("r1", UUID.randomUUID(), new RushRequest(10, 10, 0, false, 20, 5),
                List.of(new CategoryRef(UUID.randomUUID(), "North stand", 10)));
    }

    private static OrderRecord order(boolean visitor, int quantity, String status) {
        OrderRecord order = new OrderRecord(UUID.randomUUID(), visitor ? "you-abcd1234" : "demo-r1-0", quantity, visitor);
        order.update(status);
        return order;
    }

    private static List<OrderView> views(RushRun run) {
        return run.orders.values().stream().map(o -> new OrderView(o.id.toString(), o.status(), o.quantity, o.finalAtNanos())).toList();
    }

    private static Input input(RushRun run, List<CategoryView> summary, Instant now, Map<String, String> charges) {
        return new Input(summary, 10, run.confirmedTickets(), now, run.holdClockStart(), HOLD.plus(MARGIN), HOLD, MARGIN,
                views(run), charges == null ? null : new Charges(charges, System.nanoTime() + 1_000_000));
    }

    @Test
    void theSimulatedCountsLeaveTheVisitorOut() {
        RushRun run = run();
        run.addVisitorOrder(order(true, 2, "CONFIRMED"));
        run.orders.put(UUID.randomUUID(), order(false, 3, "CONFIRMED"));
        run.orders.put(UUID.randomUUID(), order(false, 1, "HELD"));

        assertThat(run.ordersByStatus()).containsEntry("CONFIRMED", 1L).containsEntry("HELD", 1L);
        assertThat(run.simulatedConfirmedTickets()).isEqualTo(3);
        assertThat(run.visitorOrdersByStatus()).containsOnly(Map.entry("CONFIRMED", 1L));
        assertThat(run.visitorConfirmedTickets()).isEqualTo(2);
        assertThat(run.confirmedTickets()).isEqualTo(5);
    }

    @Test
    void aRepeatedVisitorOrderKeepsTheFirstRecord() {
        RushRun run = run();
        OrderRecord first = order(true, 1, "HELD");
        OrderRecord again = new OrderRecord(first.id, first.buyerId, 1, true);

        assertThat(run.addVisitorOrder(first)).isSameAs(first);
        assertThat(run.addVisitorOrder(again)).isSameAs(first);
        assertThat(run.orders).hasSize(1);
    }

    @Test
    void theHoldClockStartsAtTheEndOfTheRushUnlessAVisitorOrderCameLater() throws InterruptedException {
        RushRun run = run();
        assertThat(run.holdClockStart()).isNull();

        run.addVisitorOrder(order(true, 1, "HELD"));
        assertThat(run.holdClockStart()).isNull();

        run.finish(RushRun.State.FINISHED);
        Instant ended = run.endedAt();
        assertThat(run.holdClockStart()).isEqualTo(ended);

        Thread.sleep(30);
        run.addVisitorOrder(order(true, 1, "HELD"));
        assertThat(run.holdClockStart()).isAfter(ended);
    }

    @Test
    void aVisitorOrderPlacedAfterTheRushDoesNotMakeThePromiseOfReturningHoldsFail() throws InterruptedException {
        RushRun run = run();
        run.finish(RushRun.State.FINISHED);
        Thread.sleep(30);
        run.addVisitorOrder(order(true, 2, "HELD"));
        List<CategoryView> held = List.of(new CategoryView("n", "North stand", 10, 8, 2, 0));
        Instant lastMoment = run.holdClockStart().plus(HOLD.plus(MARGIN));

        Promises.Promise holds = new Promises().check(input(run, held, lastMoment, Map.of())).get(1);

        assertThat(holds.status()).isEqualTo(Status.pending);
        Instant wouldHaveFailed = run.endedAt().plus(HOLD.plus(MARGIN)).plusMillis(1);
        assertThat(wouldHaveFailed).isBefore(lastMoment);
    }

    @Test
    void theHoldPromiseStillFailsWhenTheVisitorsTicketsStayHeldPastTheirOwnDeadline() throws InterruptedException {
        RushRun run = run();
        run.finish(RushRun.State.FINISHED);
        Thread.sleep(30);
        run.addVisitorOrder(order(true, 2, "HELD"));
        List<CategoryView> held = List.of(new CategoryView("n", "North stand", 10, 8, 2, 0));
        Instant past = run.holdClockStart().plus(HOLD.plus(MARGIN)).plusSeconds(1);

        assertThat(new Promises().check(input(run, held, past, Map.of())).get(1).status()).isEqualTo(Status.fail);
    }

    @Test
    void aVisitorsConfirmedTicketsCountTowardsPromiseOneAndCannotMakeItFailOnTheirOwn() {
        RushRun run = run();
        run.addVisitorOrder(order(true, 4, "CONFIRMED"));
        run.orders.put(UUID.randomUUID(), order(false, 6, "CONFIRMED"));
        List<CategoryView> sold = List.of(new CategoryView("n", "North stand", 10, 0, 0, 10));

        Promises.Promise one = new Promises().check(input(run, sold, Instant.now(), null)).get(0);

        assertThat(run.confirmedTickets()).isEqualTo(10);
        assertThat(one.status()).isEqualTo(Status.pass);
    }

    @Test
    void aVisitorsConfirmedOrderWithoutACharge_failsPromiseThree_likeAnyOtherOrder() {
        RushRun run = run();
        run.addVisitorOrder(order(true, 1, "CONFIRMED"));

        Promises.Promise three = new Promises().check(input(run, List.of(), Instant.now(), Map.of())).get(2);

        assertThat(three.status()).isEqualTo(Status.fail);
    }

    @Test
    void aVisitorsOrderStillInFlightKeepsPromiseThreePendingAndNeverFailsIt() {
        for (String status : new String[] {"PENDING", "HELD", "PAYING", "PAYMENT_CHECKING", "CONFIRMING"}) {
            RushRun each = run();
            each.finish(RushRun.State.FINISHED);
            each.addVisitorOrder(order(true, 1, status));

            Promises.Promise three = new Promises().check(input(each, List.of(), Instant.now(), Map.of())).get(2);

            assertThat(three.status()).as(status).isEqualTo(Status.pending);
        }
    }

    @Test
    void aVisitorsDeclinedAndRefundedOrdersMatchTheBankLikeAnyOther() {
        RushRun run = run();
        run.finish(RushRun.State.FINISHED);
        OrderRecord declined = order(true, 1, "PAYMENT_FAILED");
        OrderRecord refunded = order(true, 1, "REFUNDED");
        run.addVisitorOrder(declined);
        run.addVisitorOrder(refunded);
        Map<String, String> charges = Map.of(declined.id.toString(), "DECLINED", refunded.id.toString(), "REFUNDED");

        Promises.Promise three = new Promises().check(input(run, List.of(), Instant.now(), charges)).get(2);

        assertThat(three.status()).isEqualTo(Status.pass);
    }
}
