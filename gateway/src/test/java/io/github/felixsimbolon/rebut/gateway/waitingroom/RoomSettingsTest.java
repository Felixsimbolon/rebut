package io.github.felixsimbolon.rebut.gateway.waitingroom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

class RoomSettingsTest {

    private static final WaitingRoomProperties DEFAULTS = new WaitingRoomProperties(Duration.ofSeconds(1), 10,
            Duration.ofSeconds(60), Duration.ofSeconds(30), Duration.ofSeconds(5), Duration.ofSeconds(2),
            Duration.ofSeconds(5), Duration.ofSeconds(2), 5, 1000, DataSize.ofKilobytes(16));

    @Test
    void whatIsLeftOutTakesTheDefaults() {
        RoomSettings settings = RoomSettings.of(null, null, null, null, DEFAULTS);

        assertThat(settings).isEqualTo(new RoomSettings(10, Duration.ofSeconds(60), Duration.ofSeconds(30), null));
    }

    @Test
    void opensAtIsReadAsAnInstant() {
        assertThat(RoomSettings.of(1, null, null, "2027-01-31T12:00:00+07:00", DEFAULTS).opensAt())
                .isEqualTo(Instant.parse("2027-01-31T05:00:00Z"));
        assertThatIllegalArgumentException().isThrownBy(() -> RoomSettings.of(1, null, null, "tomorrow", DEFAULTS))
                .withMessageContaining("opensAt");
    }

    @Test
    void aRateOrADurationThatIsNotPositiveIsRefused() {
        assertThatIllegalArgumentException().isThrownBy(() -> RoomSettings.of(0, null, null, null, DEFAULTS));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> RoomSettings.of(1, Duration.ZERO, null, null, DEFAULTS));
    }
}
