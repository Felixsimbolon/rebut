package io.github.felixsimbolon.rebut.demo.rush;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderRecordTests {

    private static OrderRecord order() {
        return new OrderRecord(UUID.randomUUID(), "buyer", 2);
    }

    @Test
    void settledTimeIsZeroWhileInFlight() {
        OrderRecord order = order();
        order.update("PENDING");

        assertThat(order.finalAtNanos()).isZero();
    }

    @Test
    void aCancelledOrderIsFinalAndSettled() {
        OrderRecord order = order();
        order.update("CANCELLED");

        assertThat(order.finalAtNanos()).isNotZero();
        assertThat(OrderRecord.SETTLED).contains("CANCELLED");
    }

    @Test
    void settledTimeStaysWhenTheSameFinalStatusIsSeenAgain() {
        OrderRecord order = order();
        order.update("CONFIRMED");
        long first = order.finalAtNanos();
        order.update("CONFIRMED");

        assertThat(first).isNotZero();
        assertThat(order.finalAtNanos()).isEqualTo(first);
    }

    @Test
    void settledTimeRestarts_whenExpiredBecomesRefundedWithoutAnInBetweenLook() throws InterruptedException {
        OrderRecord order = order();
        order.update("EXPIRED");
        long expired = order.finalAtNanos();
        Thread.sleep(2);
        order.update("REFUNDED");

        assertThat(order.finalAtNanos()).isGreaterThan(expired);
    }
}
