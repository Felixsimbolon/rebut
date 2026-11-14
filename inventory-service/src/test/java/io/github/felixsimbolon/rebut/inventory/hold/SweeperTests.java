package io.github.felixsimbolon.rebut.inventory.hold;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.inventory.hold.Holds.ConfirmResult;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class SweeperTests extends HoldTestBase {

    @Autowired
    HoldSweeper sweeper;

    @Test
    void unpaidHoldComesBackOnSaleAtTheDeadline() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();
        holds.hold(order, category, 3);

        clock.advance(Duration.ofMinutes(10).minusSeconds(1));
        assertThat(sweeper.sweepAll()).isZero();
        assertThat(available(category)).isEqualTo(7);

        clock.advance(Duration.ofSeconds(1));
        assertThat(sweeper.sweepAll()).isEqualTo(1);
        assertThat(holds.find(order).orElseThrow().status()).isEqualTo(HoldStatus.EXPIRED);
        assertThat(counts(category)).isEqualTo(new Counts(10, 0, 0, 10));
    }

    @Test
    void confirmedAndRejectedHoldsAreLeftAlone() {
        UUID category = category(2);
        UUID paid = UUID.randomUUID();
        holds.hold(paid, category, 2);
        holds.confirm(paid);
        holds.hold(UUID.randomUUID(), category, 1);

        clock.advance(Duration.ofHours(1));

        assertThat(sweeper.sweepAll()).isZero();
        assertThat(counts(category)).isEqualTo(new Counts(0, 0, 2, 2));
    }

    @Test
    void confirmAfterExpiryIsTooLate() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();
        holds.hold(order, category, 2);
        clock.advance(Duration.ofMinutes(10));
        sweeper.sweepAll();

        assertThat(holds.confirm(order)).isEqualTo(ConfirmResult.TOO_LATE);
        assertThat(counts(category)).isEqualTo(new Counts(10, 0, 0, 10));
    }

    @Test
    void aBacklogBiggerThanOneBatchClearsInOneRun() {
        UUID category = category(2_000);
        for (int i = 0; i < 1_201; i++) {
            holds.hold(UUID.randomUUID(), category, 1);
        }
        clock.advance(Duration.ofMinutes(10));

        assertThat(sweeper.sweepAll()).isEqualTo(1_201);
        assertThat(counts(category)).isEqualTo(new Counts(2_000, 0, 0, 2_000));
    }

    @Test
    void sweepersRunningAtTheSameTimeGiveEachTicketBackOnce() throws Exception {
        List<UUID> categories = List.of(category(1_000), category(1_000));
        for (int i = 0; i < 1_000; i++) {
            holds.hold(UUID.randomUUID(), categories.get(i % 2), 1);
        }
        clock.advance(Duration.ofMinutes(10));

        int expired = 0;
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            List<Callable<Integer>> sweepers = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                sweepers.add(sweeper::sweepAll);
            }
            for (Future<Integer> result : pool.invokeAll(sweepers)) {
                expired += result.get();
            }
        }

        assertThat(expired).isEqualTo(1_000);
        for (UUID category : categories) {
            assertThat(counts(category)).isEqualTo(new Counts(1_000, 0, 0, 1_000));
        }
    }
}
