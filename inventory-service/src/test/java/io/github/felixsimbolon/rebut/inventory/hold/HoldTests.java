package io.github.felixsimbolon.rebut.inventory.hold;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.felixsimbolon.rebut.inventory.TestClockConfig;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HoldTests extends HoldTestBase {

    @Test
    void holdSetsTicketsAsideUntilTheDeadline() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();

        Hold hold = holds.hold(order, category, 3);

        assertThat(hold.status()).isEqualTo(HoldStatus.HELD);
        assertThat(hold.expiresAt()).isEqualTo(TestClockConfig.START.plus(Duration.ofMinutes(10)));
        assertThat(available(category)).isEqualTo(7);
        assertThat(holds.find(order)).contains(hold);
    }

    @Test
    void notEnoughTicketsIsRejectedAndTakesNothing() {
        UUID category = category(2);

        Hold hold = holds.hold(UUID.randomUUID(), category, 3);

        assertThat(hold.status()).isEqualTo(HoldStatus.REJECTED);
        assertThat(hold.expiresAt()).isNull();
        assertThat(available(category)).isEqualTo(2);
    }

    @Test
    void lastTicketsCanBeTakenExactly() {
        UUID category = category(3);

        assertThat(holds.hold(UUID.randomUUID(), category, 3).status()).isEqualTo(HoldStatus.HELD);
        assertThat(available(category)).isZero();
        assertThat(holds.hold(UUID.randomUUID(), category, 1).status()).isEqualTo(HoldStatus.REJECTED);
    }

    @Test
    void repeatedHoldForTheSameOrderTakesTicketsOnce() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();

        Hold first = holds.hold(order, category, 2);
        Hold second = holds.hold(order, category, 2);

        assertThat(second).isEqualTo(first);
        assertThat(available(category)).isEqualTo(8);
    }

    @Test
    void quantityMustBeWithinTheLimit() {
        UUID category = category(10);

        assertThatThrownBy(() -> holds.hold(UUID.randomUUID(), category, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> holds.hold(UUID.randomUUID(), category, 5)).isInstanceOf(IllegalArgumentException.class);
        assertThat(available(category)).isEqualTo(10);
    }

    @Test
    void unknownCategoryIsRefused() {
        assertThatThrownBy(() -> holds.hold(UUID.randomUUID(), UUID.randomUUID(), 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown ticket category");
    }
}
