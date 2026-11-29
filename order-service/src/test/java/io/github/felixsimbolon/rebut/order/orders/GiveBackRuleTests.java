package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GiveBackRuleTests {

    @Test
    void anOrderThatTookGivesBackWhenTheTicketsAreOnSaleAgain() {
        Set<OrderStatus> gives = EnumSet.noneOf(OrderStatus.class);
        for (OrderStatus status : OrderStatus.values()) {
            if (Orders.givesBack(status, true)) {
                gives.add(status);
            }
        }

        assertThat(gives).containsExactlyInAnyOrder(
                OrderStatus.SOLD_OUT, OrderStatus.FAILED, OrderStatus.EXPIRED, OrderStatus.PAYMENT_FAILED,
                OrderStatus.CANCELLED);
    }

    @Test
    void anOrderThatDidNotTakeNeverGivesBack() {
        for (OrderStatus status : OrderStatus.values()) {
            assertThat(Orders.givesBack(status, false)).as(status.name()).isFalse();
        }
    }

    @Test
    void aRefundedOrderGivesNothingBackBecauseExpiredAlreadyDid() {
        assertThat(Orders.givesBack(OrderStatus.REFUNDED, true)).isFalse();
        assertThat(Orders.givesBack(OrderStatus.REFUND_PENDING, true)).isFalse();
    }
}
