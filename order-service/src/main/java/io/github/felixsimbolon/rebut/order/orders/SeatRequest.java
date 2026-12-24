package io.github.felixsimbolon.rebut.order.orders;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Which seats of a reserved category the buyer asked for. Without seatIds Inventory picks them, side by side unless
 * together is false. NONE is also what a general category's order asks.
 */
public record SeatRequest(List<UUID> seatIds, Boolean together) {

    public static final SeatRequest NONE = new SeatRequest(List.of(), null);

    public SeatRequest {
        seatIds = seatIds == null ? List.of() : List.copyOf(seatIds);
    }

    /** One spelling per request, stored on the order to tell a retry from a different request. Null for NONE. */
    String stored() {
        if (!seatIds.isEmpty()) {
            return seatIds.stream().map(UUID::toString).sorted().collect(Collectors.joining(","));
        }
        return Boolean.FALSE.equals(together) ? "APART" : null;
    }
}
