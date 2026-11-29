package io.github.felixsimbolon.rebut.order.stock;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.order.stock.Reconciliation.Kind;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

class ReconciliationTests {

    @Test
    void aMissingCounterIsFilledWithInventoryMinusPendingOrders() {
        Reconciliation decision = Reconciliation.decide(OptionalLong.empty(), 10, 3);

        assertThat(decision.kind()).isEqualTo(Kind.FILL);
        assertThat(decision.target()).isEqualTo(7);
    }

    @Test
    void aCounterBelowTheTargetIsRaisedEvenWithPendingOrders() {
        Reconciliation decision = Reconciliation.decide(OptionalLong.of(2), 10, 3);

        assertThat(decision.kind()).isEqualTo(Kind.RAISE);
        assertThat(decision.delta()).isEqualTo(5);
    }

    @Test
    void aCounterAboveTheTargetIsLoweredWhenNoOrderIsPending() {
        Reconciliation decision = Reconciliation.decide(OptionalLong.of(10), 6, 0);

        assertThat(decision.kind()).isEqualTo(Kind.LOWER);
        assertThat(decision.delta()).isEqualTo(-4);
    }

    @Test
    void aCounterAboveTheTargetIsLeftAloneWhileAnOrderIsPending() {
        Reconciliation decision = Reconciliation.decide(OptionalLong.of(10), 6, 2);

        assertThat(decision.kind()).isEqualTo(Kind.NONE);
    }

    @Test
    void aCounterAtTheTargetIsLeftAlone() {
        assertThat(Reconciliation.decide(OptionalLong.of(7), 10, 3).kind()).isEqualTo(Kind.NONE);
    }

    @Test
    void theTargetNeverGoesBelowZero() {
        Reconciliation decision = Reconciliation.decide(OptionalLong.empty(), 2, 5);

        assertThat(decision.target()).isZero();
    }
}
