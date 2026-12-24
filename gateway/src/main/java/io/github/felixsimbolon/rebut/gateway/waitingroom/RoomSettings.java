package io.github.felixsimbolon.rebut.gateway.waitingroom;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import org.jspecify.annotations.Nullable;

/**
 * What the admin asks a room to be, checked and with the defaults filled in.
 *
 * @param opensAt when the lobby is drawn into a line; null leaves the room as it is, which for a new room means
 *                buyers queue in arrival order at once
 */
record RoomSettings(int rate, Duration tokenWindow, Duration abandonAfter, @Nullable Instant opensAt) {

    /** @throws IllegalArgumentException with the words the admin gets back */
    static RoomSettings of(@Nullable Integer rate, @Nullable Duration tokenWindow, @Nullable Duration abandonAfter,
            @Nullable String opensAt, WaitingRoomProperties defaults) {
        int roomRate = rate != null ? rate : defaults.defaultRate();
        Duration window = tokenWindow != null ? tokenWindow : defaults.defaultTokenWindow();
        Duration abandon = abandonAfter != null ? abandonAfter : defaults.defaultAbandonAfter();
        if (roomRate < 1 || window.toMillis() < 1 || abandon.toMillis() < 1) {
            throw new IllegalArgumentException("rate, tokenWindow and abandonAfter must be positive");
        }
        return new RoomSettings(roomRate, window, abandon, instant(opensAt));
    }

    private static @Nullable Instant instant(@Nullable String opensAt) {
        if (opensAt == null || opensAt.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(opensAt.strip());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("opensAt must be an instant such as 2027-01-31T12:00:00Z");
        }
    }
}
