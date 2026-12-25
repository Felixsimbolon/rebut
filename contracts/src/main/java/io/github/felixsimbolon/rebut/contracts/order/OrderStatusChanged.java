package io.github.felixsimbolon.rebut.contracts.order;

import java.util.UUID;

/**
 * An order moved to {@code status}, an OrderStatus name of the order service. Sent on
 * {@link io.github.felixsimbolon.rebut.contracts.Channels#ORDER_STATUS} after the change committed.
 */
public record OrderStatusChanged(UUID orderId, String status) {
}
