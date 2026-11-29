package io.github.felixsimbolon.rebut.demo.promise;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.demo.Backend.CategoryView;
import io.github.felixsimbolon.rebut.demo.promise.Promises.Charges;
import io.github.felixsimbolon.rebut.demo.promise.Promises.Input;
import io.github.felixsimbolon.rebut.demo.promise.Promises.OrderView;
import io.github.felixsimbolon.rebut.demo.promise.Promises.Promise;
import io.github.felixsimbolon.rebut.demo.promise.Promises.Status;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PromisesTests {

    private static final Instant NOW = Instant.parse("2026-11-18T10:00:00Z");
    private static final Duration HOLD = Duration.ofMinutes(10);
    private static final Duration MARGIN = Duration.ofSeconds(15);

    private static CategoryView stand(int total, int available, long held, long sold) {
        return new CategoryView("id", "North stand", total, available, held, sold);
    }

    private static Input input(List<CategoryView> summary, long confirmed, Instant now, Instant endedAt,
            List<OrderView> orders, Charges charges) {
        return new Input(summary, 10, confirmed, now, endedAt, HOLD.plus(MARGIN), HOLD, MARGIN, orders, charges);
    }

    private static Input summaryOnly(List<CategoryView> summary) {
        return input(summary, 0, NOW, null, List.of(), null);
    }

    private static Promise promise(Promises promises, Input in, int number) {
        return promises.check(in).get(number - 1);
    }

    @Test
    void oversellingPasses_whenTheCountsAddUp() {
        Promise one = promise(new Promises(), summaryOnly(List.of(stand(10, 5, 3, 2))), 1);

        assertThat(one.status()).isEqualTo(Status.pass);
    }

    @Test
    void oversellingFails_whenSoldAndHeldAreMoreThanTheTotal() {
        Promise one = promise(new Promises(), summaryOnly(List.of(stand(10, 0, 6, 6))), 1);

        assertThat(one.status()).isEqualTo(Status.fail);
        assertThat(one.detail()).contains("North stand");
    }

    @Test
    void oversellingFails_whenTheCountsDoNotAddUpToTheTotal() {
        Promise one = promise(new Promises(), summaryOnly(List.of(stand(10, 5, 3, 1))), 1);

        assertThat(one.status()).isEqualTo(Status.fail);
    }

    @Test
    void oversellingFails_whenMoreTicketsWereConfirmedThanExist() {
        Promise one = promise(new Promises(), input(List.of(stand(10, 5, 3, 2)), 11, NOW, null, List.of(), null), 1);

        assertThat(one.status()).isEqualTo(Status.fail);
        assertThat(one.detail()).contains("11");
    }

    @Test
    void aBreachIsRememberedEvenWhenALaterReadLooksFine() {
        Promises promises = new Promises();
        promise(promises, summaryOnly(List.of(stand(10, 0, 6, 6))), 1);

        assertThat(promise(promises, summaryOnly(List.of(stand(10, 5, 3, 2))), 1).status()).isEqualTo(Status.fail);
    }

    @Test
    void oversellingIsPending_whenInventoryDoesNotAnswer() {
        assertThat(promise(new Promises(), summaryOnly(null), 1).status()).isEqualTo(Status.pending);
    }

    @Test
    void holdsArePending_untilTheRushEnds() {
        assertThat(promise(new Promises(), summaryOnly(List.of(stand(10, 5, 5, 0))), 2).status()).isEqualTo(Status.pending);
    }

    @Test
    void holdsPass_whenNothingIsHeldAfterTheRush() {
        Input in = input(List.of(stand(10, 8, 0, 2)), 2, NOW, NOW.minusSeconds(5), List.of(), null);

        assertThat(promise(new Promises(), in, 2).status()).isEqualTo(Status.pass);
    }

    @Test
    void holdsStayPending_insideTheHoldTimeAndFailPastIt() {
        Promises promises = new Promises();
        List<CategoryView> held = List.of(stand(10, 5, 5, 0));

        Input inside = input(held, 0, NOW.plus(HOLD), NOW, List.of(), null);
        assertThat(promise(promises, inside, 2).status()).isEqualTo(Status.pending);

        Input past = input(held, 0, NOW.plus(HOLD).plus(MARGIN).plusSeconds(1), NOW, List.of(), null);
        Promise two = promise(promises, past, 2);
        assertThat(two.status()).isEqualTo(Status.fail);
        assertThat(two.detail()).contains("5 tickets");
    }

    @Test
    void holdsPassIsKept_onceTheyAreBack() {
        Promises promises = new Promises();
        promise(promises, input(List.of(stand(10, 10, 0, 0)), 0, NOW, NOW, List.of(), null), 2);

        Input later = input(List.of(stand(10, 5, 5, 0)), 0, NOW.plusSeconds(1), NOW, List.of(), null);
        assertThat(promise(promises, later, 2).status()).isEqualTo(Status.pass);
    }

    @Test
    void holdRuleNamesTheTimesItUses() {
        Promise two = promise(new Promises(), summaryOnly(List.of(stand(10, 10, 0, 0))), 2);

        assertThat(two.rule()).contains("10 min").contains("15 s");
    }

    private static final long LATER = 1_000;

    private static Input money(List<OrderView> orders, Map<String, String> charges, Instant endedAt) {
        return input(List.of(stand(10, 10, 0, 0)), 0, NOW, endedAt, orders, new Charges(charges, LATER));
    }

    private static OrderView order(String id, String status) {
        return new OrderView(id + "-0000-0000", status, 1, 500);
    }

    @Test
    void moneyPasses_whenEverySettledOrderMatchesTheBank() {
        List<OrderView> orders = List.of(order("a", "CONFIRMED"), order("b", "REFUNDED"), order("c", "PAYMENT_FAILED"),
                order("d", "SOLD_OUT"), order("e", "EXPIRED"));
        Map<String, String> charges = Map.of("a-0000-0000", "CHARGED", "b-0000-0000", "REFUNDED", "c-0000-0000", "DECLINED");

        assertThat(promise(new Promises(), money(orders, charges, NOW), 3).status()).isEqualTo(Status.pass);
    }

    @Test
    void moneyFails_whenAConfirmedOrderHasNoCharge() {
        Promise three = promise(new Promises(), money(List.of(order("a", "CONFIRMED")), Map.of(), NOW), 3);

        assertThat(three.status()).isEqualTo(Status.fail);
        assertThat(three.detail()).contains("a-0000-0").contains("no charge");
    }

    @Test
    void moneyFails_whenASoldOutOrderWasCharged() {
        Promise three = promise(new Promises(), money(List.of(order("a", "SOLD_OUT")), Map.of("a-0000-0000", "CHARGED"), null), 3);

        assertThat(three.status()).isEqualTo(Status.fail);
    }

    @Test
    void moneyFails_whenARefundedOrderIsStillCharged() {
        Promise three = promise(new Promises(), money(List.of(order("a", "REFUNDED")), Map.of("a-0000-0000", "CHARGED"), null), 3);

        assertThat(three.status()).isEqualTo(Status.fail);
    }

    @Test
    void aCancelledOrderMatchesWhenTheBankNeverChargedIt() {
        List<OrderView> orders = List.of(order("a", "CANCELLED"));

        assertThat(promise(new Promises(), money(orders, Map.of(), NOW), 3).status()).isEqualTo(Status.pass);
    }

    @Test
    void moneyFails_whenACancelledOrderWasCharged() {
        Promise three = promise(new Promises(), money(List.of(order("a", "CANCELLED")), Map.of("a-0000-0000", "CHARGED"), null), 3);

        assertThat(three.status()).isEqualTo(Status.fail);
        assertThat(three.detail()).contains("CANCELLED");
    }

    @Test
    void anExpiredOrderWithACharge_isStillMovingTowardsItsRefund() {
        Promise three = promise(new Promises(), money(List.of(order("a", "EXPIRED")), Map.of("a-0000-0000", "CHARGED"), NOW), 3);

        assertThat(three.status()).isEqualTo(Status.pending);
    }

    @Test
    void anOrderThatSettledAfterTheChargesWereReadIsNotJudgedYet() {
        OrderView late = new OrderView("a-0000-0000", "CONFIRMED", 1, LATER + 1);

        Promise three = promise(new Promises(), money(List.of(late), Map.of(), null), 3);

        assertThat(three.status()).isEqualTo(Status.pending);
    }

    @Test
    void ordersStillInFlightKeepMoneyPendingEvenAfterTheRush() {
        Promise three = promise(new Promises(), money(List.of(new OrderView("a-0000-0000", "PAYING", 1, 0)), Map.of(), NOW), 3);

        assertThat(three.status()).isEqualTo(Status.pending);
    }

    @Test
    void moneyIsPending_whenTheBankDoesNotAnswer() {
        Input in = input(List.of(stand(10, 10, 0, 0)), 0, NOW, NOW, List.of(order("a", "CONFIRMED")), null);

        assertThat(promise(new Promises(), in, 3).status()).isEqualTo(Status.pending);
    }
}
