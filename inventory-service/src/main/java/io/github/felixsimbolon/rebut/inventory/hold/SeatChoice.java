package io.github.felixsimbolon.rebut.inventory.hold;

import java.util.List;
import java.util.UUID;

/**
 * Which seats of a reserved category a buyer asked for: the ones in seatIds, or else any, side by side in one row
 * when together is true. A general category accepts only BEST.
 */
public record SeatChoice(List<UUID> seatIds, boolean together) {

    public static final SeatChoice BEST = new SeatChoice(List.of(), true);

    public SeatChoice {
        seatIds = List.copyOf(seatIds);
    }
}
