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
            Duration.ofSeconds(5), Duration.ofSeconds(2), 5, 1000, DataSize.ofKilobytes(16), Duration.ofSeconds(5),
            null, 2, 10, 1, 100, Duration.ofSeconds(1), 0.05);

    @Test
    void whatIsLeftOutTakesTheDefaults() {
        assertThat(fixed(null, null, null)).isEqualTo(
                new RoomSettings(10, Duration.ofSeconds(60), Duration.ofSeconds(30), null, null));
    }

    @Test
    void theAdjustIntervalIsTheHealthWindowUnlessSet() {
        assertThat(DEFAULTS.adjustInterval()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void opensAtIsReadAsAnInstant() {
        assertThat(fixed(1, null, "2027-01-31T12:00:00+07:00").opensAt())
                .isEqualTo(Instant.parse("2027-01-31T05:00:00Z"));
        assertThatIllegalArgumentException().isThrownBy(() -> fixed(1, null, "tomorrow"))
                .withMessageContaining("opensAt");
    }

    @Test
    void aRateOrADurationThatIsNotPositiveIsRefused() {
        assertThatIllegalArgumentException().isThrownBy(() -> fixed(0, null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> fixed(1, Duration.ZERO, null));
    }

    @Test
    void anAdaptiveRoomStartsAtItsRateOrElseAtItsMinimum() {
        RoomSettings settings = adaptive(null, 3, 30, null, null);

        assertThat(settings.rate()).isEqualTo(3);
        assertThat(settings.adaptive())
                .isEqualTo(new RoomSettings.Adaptive(3, 30, Duration.ofSeconds(1), 0.05));
        assertThat(adaptive(20, 3, 30, null, null).rate()).isEqualTo(20);
        assertThat(adaptive(null, null, null, null, null).adaptive().maxRate()).isEqualTo(100);
    }

    @Test
    void adaptiveLimitsThatMakeNoSenseAreRefused() {
        assertThatIllegalArgumentException().isThrownBy(() -> adaptive(2, 3, 30, null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> adaptive(31, 3, 30, null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> adaptive(null, 0, 30, null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> adaptive(null, 30, 3, null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> adaptive(null, 1, 3, Duration.ZERO, null));
        assertThatIllegalArgumentException().isThrownBy(() -> adaptive(null, 1, 3, null, 1.5));
        assertThatIllegalArgumentException().isThrownBy(() -> adaptive(null, 1, 3, null, -0.1));
        assertThatIllegalArgumentException().isThrownBy(() -> adaptive(null, 1, 3, null, Double.NaN));
    }

    @Test
    void theModeIsOneOfTwoAndTheAdaptiveSettingsNeedIt() {
        assertThatIllegalArgumentException().isThrownBy(
                () -> RoomSettings.of(1, null, null, null, "FAST", null, null, null, null, DEFAULTS));
        assertThatIllegalArgumentException().isThrownBy(
                () -> RoomSettings.of(1, null, null, null, null, 1, null, null, null, DEFAULTS))
                .withMessageContaining("ADAPTIVE");
    }

    private static RoomSettings fixed(Integer rate, Duration tokenWindow, String opensAt) {
        return RoomSettings.of(rate, tokenWindow, null, opensAt, null, null, null, null, null, DEFAULTS);
    }

    private static RoomSettings adaptive(Integer rate, Integer min, Integer max, Duration target, Double errors) {
        return RoomSettings.of(rate, null, null, null, "adaptive", min, max, target, errors, DEFAULTS);
    }
}
