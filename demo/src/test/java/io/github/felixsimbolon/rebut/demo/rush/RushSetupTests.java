package io.github.felixsimbolon.rebut.demo.rush;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.felixsimbolon.rebut.demo.DemoProperties;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RushSetupTests {

    private static final DemoProperties PROPS = new DemoProperties(null, null, null, null, Map.of(), null, null, null,
            Duration.ofMinutes(10), Duration.ofSeconds(15), Duration.ofMillis(500), Duration.ofSeconds(20),
            new DemoProperties.Limits(5000, 2000, 100, 120, 500), new DemoProperties.Defaults(200, 60, 5, true, 20, 10), 4);

    @Test
    void everyTicketLandsInAStandAndEveryStandGetsOne() {
        for (int tickets : new int[] {8, 9, 31, 60, 250, 999, 2000}) {
            var stands = Stands.split(tickets);

            assertThat(stands).hasSize(4);
            assertThat(stands.stream().mapToInt(Stands.Stand::total).sum()).isEqualTo(tickets);
            assertThat(stands).allSatisfy(stand -> assertThat(stand.total()).isPositive());
        }
    }

    @Test
    void missingFieldsTakeTheDefaults() {
        RushRequest request = new RushRequest(null, null, null, null, null, null).resolved(PROPS);

        assertThat(request).isEqualTo(new RushRequest(200, 60, 5, true, 20, 10));
    }

    @Test
    void valuesOverTheLimitsAreRefusedByName() {
        assertThatThrownBy(() -> new RushRequest(5001, null, null, null, null, null).resolved(PROPS))
                .hasMessageContaining("buyers");
        assertThatThrownBy(() -> new RushRequest(null, 2001, null, null, null, null).resolved(PROPS))
                .hasMessageContaining("tickets");
        assertThatThrownBy(() -> new RushRequest(null, 7, null, null, null, null).resolved(PROPS))
                .hasMessageContaining("tickets");
        assertThatThrownBy(() -> new RushRequest(null, null, 101, null, null, null).resolved(PROPS))
                .hasMessageContaining("bots");
        assertThatThrownBy(() -> new RushRequest(null, null, null, true, 501, null).resolved(PROPS))
                .hasMessageContaining("admitRate");
        assertThatThrownBy(() -> new RushRequest(0, null, null, null, null, null).resolved(PROPS))
                .hasMessageContaining("buyers");
    }

    @Test
    void theAdmitRateIsNotCheckedWithoutARoom() {
        assertThat(new RushRequest(null, null, null, false, 0, null).resolved(PROPS).waitingRoom()).isFalse();
    }

    @Test
    void phasesMoveOneBuyerAtATime() {
        Phases phases = new Phases(3);

        Phases.Phase phase = phases.move(Phases.Phase.SCHEDULED, Phases.Phase.QUEUED);
        phases.move(phase, Phases.Phase.DONE);

        assertThat(phases.view()).containsEntry("scheduled", 2).containsEntry("queued", 0).containsEntry("done", 1);
    }

    @Test
    void tallyKeepsAnswersApart() {
        Tally tally = new Tally();
        for (int status : new int[] {202, 202, 429, 403, 503, 0, 400}) {
            tally.record(status);
        }

        assertThat(tally.view()).isEqualTo(new Tally.View(2, 1, 1, 2, 1));
    }

    @Test
    void anOrderIsFinalOnlyWhileItsStatusIsAFinalOne() {
        OrderRecord order = new OrderRecord(java.util.UUID.randomUUID(), "b", 2);
        assertThat(order.finalAtNanos()).isZero();

        order.update("EXPIRED");
        long first = order.finalAtNanos();
        assertThat(first).isNotZero();

        order.update("REFUND_PENDING");
        assertThat(order.finalAtNanos()).isZero();
    }

    @Test
    void arrivalsSpreadOverTheWholeRampEvenWithMoreBuyersThanMilliseconds() {
        RushRequest request = new RushRequest(5000, 60, 0, false, 1, 7);

        assertThat(RushDriver.arrivalMillis(0, request)).isZero();
        assertThat(RushDriver.arrivalMillis(2500, request)).isEqualTo(3500);
        assertThat(RushDriver.arrivalMillis(4999, request)).isEqualTo(6998);
    }
}
