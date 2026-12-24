package io.github.felixsimbolon.rebut.gateway.waitingroom;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import org.jspecify.annotations.Nullable;

/**
 * What the admin asks a room to be, checked and with the defaults filled in.
 *
 * @param rate     buyers let in per second; where an adaptive room starts
 * @param opensAt  when the lobby is drawn into a line; null leaves the room as it is, which for a new room means
 *                 buyers queue in arrival order at once
 * @param adaptive the limits the rate moves within; null for a fixed rate
 */
record RoomSettings(int rate, Duration tokenWindow, Duration abandonAfter, @Nullable Instant opensAt,
        @Nullable Adaptive adaptive) {

    record Adaptive(int minRate, int maxRate, Duration targetP95, double maxErrorShare) {
    }

    /** @throws IllegalArgumentException with the words the admin gets back */
    static RoomSettings of(@Nullable Integer rate, @Nullable Duration tokenWindow, @Nullable Duration abandonAfter,
            @Nullable String opensAt, @Nullable String mode, @Nullable Integer minRate, @Nullable Integer maxRate,
            @Nullable Duration targetP95, @Nullable Double maxErrorShare, WaitingRoomProperties defaults) {
        Duration window = tokenWindow != null ? tokenWindow : defaults.defaultTokenWindow();
        Duration abandon = abandonAfter != null ? abandonAfter : defaults.defaultAbandonAfter();
        Adaptive adaptive = null;
        int roomRate;
        if (isAdaptive(mode)) {
            adaptive = new Adaptive(minRate != null ? minRate : defaults.defaultMinRate(),
                    maxRate != null ? maxRate : defaults.defaultMaxRate(),
                    targetP95 != null ? targetP95 : defaults.defaultTargetP95(),
                    maxErrorShare != null ? maxErrorShare : defaults.defaultMaxErrorShare());
            roomRate = rate != null ? rate : adaptive.minRate();
            if (adaptive.minRate() < 1 || roomRate < adaptive.minRate() || adaptive.maxRate() < roomRate) {
                throw new IllegalArgumentException("An adaptive room needs 1 <= minRate <= rate <= maxRate");
            }
            if (adaptive.targetP95().toMillis() < 1) {
                throw new IllegalArgumentException("targetP95 must be positive");
            }
            // Written so that NaN fails too.
            if (!(adaptive.maxErrorShare() >= 0 && adaptive.maxErrorShare() <= 1)) {
                throw new IllegalArgumentException("maxErrorShare must be between 0 and 1");
            }
        } else {
            // Ignoring them would leave an admin who forgot the mode believing the rate adapts.
            if (minRate != null || maxRate != null || targetP95 != null || maxErrorShare != null) {
                throw new IllegalArgumentException(
                        "minRate, maxRate, targetP95 and maxErrorShare need mode ADAPTIVE");
            }
            roomRate = rate != null ? rate : defaults.defaultRate();
        }
        if (roomRate < 1 || window.toMillis() < 1 || abandon.toMillis() < 1) {
            throw new IllegalArgumentException("rate, tokenWindow and abandonAfter must be positive");
        }
        return new RoomSettings(roomRate, window, abandon, instant(opensAt), adaptive);
    }

    private static boolean isAdaptive(@Nullable String mode) {
        if (mode == null || mode.equalsIgnoreCase("FIXED")) {
            return false;
        }
        if (mode.equalsIgnoreCase("ADAPTIVE")) {
            return true;
        }
        throw new IllegalArgumentException("mode must be FIXED or ADAPTIVE");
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
