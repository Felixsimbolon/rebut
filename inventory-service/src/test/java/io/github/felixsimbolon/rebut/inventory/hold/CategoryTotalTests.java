package io.github.felixsimbolon.rebut.inventory.hold;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/** Changing a category's total while buyers take and give back tickets must never sell a ticket that does not exist. */
class CategoryTotalTests extends HoldTestBase {

    @Test
    void aSmallerTotalNeverCutsIntoHeldOrSoldTickets() {
        UUID category = category(10);
        UUID sold = UUID.randomUUID();
        holds.hold(sold, category, 4);
        holds.confirm(sold);
        holds.hold(UUID.randomUUID(), category, 3);

        assertThat(catalog.updateCategory(category, null, null, 6)).isEmpty();
        assertThat(counts(category)).isEqualTo(new Counts(3, 3, 4, 10));

        assertThat(catalog.updateCategory(category, null, null, 7)).isPresent();
        assertThat(counts(category)).isEqualTo(new Counts(0, 3, 4, 7));
    }

    @Test
    void aReleaseAfterAShrinkGivesBackIntoTheSmallerTotal() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();
        holds.hold(order, category, 4);
        catalog.updateCategory(category, null, null, 4);

        holds.release(order);

        assertThat(counts(category)).isEqualTo(new Counts(4, 0, 0, 4));
    }

    @Test
    void buyersAndTotalChangesAtOnceKeepEveryTicketAccountedFor() throws Exception {
        UUID category = category(60);
        AtomicBoolean running = new AtomicBoolean(true);
        List<Counts> violations = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch start = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                Future<?> checker = pool.submit(() -> {
                    while (running.get()) {
                        Counts c = counts(category);
                        if (c.available() + c.held() + c.sold() != c.total() || c.available() < 0) {
                            violations.add(c);
                        }
                    }
                });
                List<Future<?>> work = new ArrayList<>();
                for (int i = 0; i < 600; i++) {
                    int action = i % 3;
                    work.add(pool.submit(() -> {
                        start.await();
                        ThreadLocalRandom random = ThreadLocalRandom.current();
                        switch (action) {
                            case 0 -> holds.hold(UUID.randomUUID(), category, 1 + random.nextInt(4));
                            case 1 -> {
                                UUID order = UUID.randomUUID();
                                holds.hold(order, category, 1 + random.nextInt(4));
                                holds.confirm(order);
                            }
                            default -> catalog.updateCategory(category, null, null, 10 + random.nextInt(100));
                        }
                        return null;
                    }));
                }
                start.countDown();
                for (Future<?> future : work) {
                    future.get(60, TimeUnit.SECONDS);
                }
                running.set(false);
                checker.get(60, TimeUnit.SECONDS);
            } finally {
                // Otherwise a failed or stuck buyer leaves the checker looping and close() waiting for it for ever.
                running.set(false);
                pool.shutdownNow();
            }
        }

        assertThat(violations).isEmpty();
        Counts end = counts(category);
        assertThat(end.available() + end.held() + end.sold()).isEqualTo(end.total());
        assertThat(end.available()).isNotNegative();
    }
}
