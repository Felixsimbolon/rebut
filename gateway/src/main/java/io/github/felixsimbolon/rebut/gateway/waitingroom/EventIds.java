package io.github.felixsimbolon.rebut.gateway.waitingroom;

import java.util.UUID;

final class EventIds {

    private EventIds() {
    }

    /** Lower case and dashed, or null; the same form is used in every Redis key and in the category map. */
    static String canonical(String value) {
        try {
            return UUID.fromString(value).toString();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
