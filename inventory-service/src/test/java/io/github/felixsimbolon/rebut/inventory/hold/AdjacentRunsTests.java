package io.github.felixsimbolon.rebut.inventory.hold;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.inventory.hold.Seats.FreeSeat;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Which sets of free seats count as side by side, and in what order they are tried. */
class AdjacentRunsTests {

    private final List<FreeSeat> free = new ArrayList<>();

    @Test
    void theFrontRowComesFirstAndItsMiddleBeforeItsEnds() {
        row("A", 6, 1, 2, 3, 4, 5, 6);
        row("B", 6, 1, 2, 3, 4, 5, 6);

        assertThat(labels(Seats.runs(free, 2))).startsWith("A3 A4", "A2 A3", "A4 A5", "A1 A2", "A5 A6", "B3 B4");
    }

    @Test
    void aGapOrTheEndOfARowBreaksARun() {
        row("A", 6, 1, 2, 4, 5);
        row("B", 6, 6);
        row("C", 6, 1);

        assertThat(labels(Seats.runs(free, 2))).containsExactlyInAnyOrder("A1 A2", "A4 A5");
        assertThat(Seats.runs(free, 3)).isEmpty();
    }

    @Test
    void oneSeatIsARunOfItsOwn() {
        row("A", 3, 1, 3);

        assertThat(labels(Seats.runs(free, 1))).containsExactly("A1", "A3");
    }

    // Ranked as the seat table ranks them: the row first, then the distance from the middle.
    private void row(String label, int seatsPerRow, int... numbers) {
        for (int number : numbers) {
            int rank = (label.charAt(0) - 'A' + 1) * 10_000 + Math.abs(2 * number - (seatsPerRow + 1));
            free.add(new FreeSeat(id(label + number), "", label, number, rank));
        }
    }

    private static UUID id(String label) {
        return new UUID(label.charAt(0), Integer.parseInt(label.substring(1)));
    }

    private static List<String> labels(List<List<UUID>> runs) {
        return runs.stream().map(run -> String.join(" ", run.stream()
                .map(id -> "" + (char) id.getMostSignificantBits() + id.getLeastSignificantBits())
                .toList())).toList();
    }
}
