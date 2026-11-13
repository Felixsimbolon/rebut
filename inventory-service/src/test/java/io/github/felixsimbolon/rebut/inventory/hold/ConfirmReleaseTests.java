package io.github.felixsimbolon.rebut.inventory.hold;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.inventory.hold.Holds.ConfirmResult;
import io.github.felixsimbolon.rebut.inventory.hold.Holds.ReleaseResult;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ConfirmReleaseTests extends HoldTestBase {

    @Test
    void confirmTurnsHeldTicketsIntoSold() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();
        holds.hold(order, category, 2);

        assertThat(holds.confirm(order)).isEqualTo(ConfirmResult.CONFIRMED);

        assertThat(counts(category)).isEqualTo(new Counts(8, 0, 2, 10));
    }

    @Test
    void confirmingTwiceIsStillConfirmed() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();
        holds.hold(order, category, 2);
        holds.confirm(order);

        assertThat(holds.confirm(order)).isEqualTo(ConfirmResult.CONFIRMED);
        assertThat(counts(category)).isEqualTo(new Counts(8, 0, 2, 10));
    }

    @Test
    void confirmAfterTheDeadlineIsAcceptedWhileTheHoldIsStillHeld() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();
        holds.hold(order, category, 2);
        clock.advance(Duration.ofMinutes(11));

        assertThat(holds.confirm(order)).isEqualTo(ConfirmResult.CONFIRMED);
    }

    @Test
    void confirmAfterReleaseIsTooLate() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();
        holds.hold(order, category, 2);
        holds.release(order);

        assertThat(holds.confirm(order)).isEqualTo(ConfirmResult.TOO_LATE);
        assertThat(counts(category)).isEqualTo(new Counts(10, 0, 0, 10));
    }

    @Test
    void confirmOfARejectedOrUnknownOrderConfirmsNothing() {
        UUID category = category(1);
        UUID rejected = UUID.randomUUID();
        holds.hold(rejected, category, 2);

        assertThat(holds.confirm(rejected)).isEqualTo(ConfirmResult.NOT_HELD);
        assertThat(holds.confirm(UUID.randomUUID())).isEqualTo(ConfirmResult.NOT_FOUND);
        assertThat(counts(category)).isEqualTo(new Counts(1, 0, 0, 1));
    }

    @Test
    void releaseGivesTheTicketsBack() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();
        holds.hold(order, category, 3);

        assertThat(holds.release(order)).isEqualTo(ReleaseResult.RELEASED);

        assertThat(holds.find(order).orElseThrow().status()).isEqualTo(HoldStatus.RELEASED);
        assertThat(counts(category)).isEqualTo(new Counts(10, 0, 0, 10));
    }

    @Test
    void releasingTwiceGivesTheTicketsBackOnce() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();
        holds.hold(order, category, 3);
        holds.release(order);

        assertThat(holds.release(order)).isEqualTo(ReleaseResult.RELEASED);
        assertThat(available(category)).isEqualTo(10);
    }

    @Test
    void confirmedTicketsCannotBeReleased() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();
        holds.hold(order, category, 3);
        holds.confirm(order);

        assertThat(holds.release(order)).isEqualTo(ReleaseResult.ALREADY_CONFIRMED);
        assertThat(counts(category)).isEqualTo(new Counts(7, 0, 3, 10));
    }

    @Test
    void releaseOfAnUnknownOrderIsNotFound() {
        assertThat(holds.release(UUID.randomUUID())).isEqualTo(ReleaseResult.NOT_FOUND);
    }

    @Test
    void aRejectedOrderStaysRejectedAfterTicketsComeBack() {
        UUID category = category(2);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        holds.hold(first, category, 2);
        assertThat(holds.hold(second, category, 2).status()).isEqualTo(HoldStatus.REJECTED);

        holds.release(first);

        assertThat(holds.hold(second, category, 2).status()).isEqualTo(HoldStatus.REJECTED);
        assertThat(available(category)).isEqualTo(2);
    }
}
