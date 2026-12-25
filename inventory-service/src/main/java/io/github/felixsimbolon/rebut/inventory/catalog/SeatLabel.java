package io.github.felixsimbolon.rebut.inventory.catalog;

/** How a seat is written on the seat map and on the order, for example "Floor A12", or "A12" without a section. */
public final class SeatLabel {

    private SeatLabel() {
    }

    public static String of(String section, String row, int number) {
        String seat = row + number;
        return section.isEmpty() ? seat : section + " " + seat;
    }
}
