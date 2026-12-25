package io.github.felixsimbolon.rebut.inventory.hold;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.inventory.hold.Holds.ConfirmResult;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Each test releases every thread at once from a latch, so the work really overlaps in Postgres. */
class ConcurrencyTests extends HoldTestBase {

    @Autowired
    HoldSweeper sweeper;

    @Test
    void manyBuyersAtOnceNeverGetMoreTicketsThanExist() throws Exception {
        UUID category = category(100);
        Random random = new Random(42);
        List<Integer> quantities = new ArrayList<>();
        for (int i = 0; i < 1_000; i++) {
            quantities.add(1 + random.nextInt(4));
        }

        List<Hold> results = runAtOnce(quantities.stream()
                .map(quantity -> (Task<Hold>) () -> holds.hold(UUID.randomUUID(), category, quantity))
                .toList());

        int granted = results.stream().filter(h -> h.status() == HoldStatus.HELD).mapToInt(Hold::quantity).sum();
        assertThat(granted).isLessThanOrEqualTo(100);
        assertThat(counts(category)).isEqualTo(new Counts(100 - granted, granted, 0, 100));
        assertThat(jdbc.sql("SELECT count(*) FROM hold WHERE category_id = :id").param("id", category).query(Integer.class).single())
                .isEqualTo(1_000);
    }

    @Test
    void ticketsAreNeverLostOrCreatedWhileEverythingRunsAtOnce() throws Exception {
        UUID category = category(50);
        List<UUID> orders = Collections.synchronizedList(new ArrayList<>());
        AtomicBoolean running = new AtomicBoolean(true);
        List<Counts> violations = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger checks = new AtomicInteger();

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> checker = pool.submit(() -> {
                while (running.get()) {
                    Counts c = counts(category);
                    if (c.available() + c.held() + c.sold() != c.total() || c.available() < 0) {
                        violations.add(c);
                    }
                    checks.incrementAndGet();
                }
            });

            List<Task<Object>> work = new ArrayList<>();
            Random random = new Random(7);
            for (int i = 0; i < 2_000; i++) {
                int action = random.nextInt(10);
                int quantity = 1 + random.nextInt(4);
                work.add(() -> {
                    switch (action) {
                        case 0, 1, 2, 3 -> orders.add(holds.hold(UUID.randomUUID(), category, quantity).orderId());
                        case 4, 5 -> randomOrder(orders).ifPresent(holds::confirm);
                        case 6, 7 -> randomOrder(orders).ifPresent(holds::release);
                        case 8 -> clock.advance(Duration.ofMinutes(3));
                        default -> sweeper.sweepAll();
                    }
                    return null;
                });
            }
            try {
                runAtOnce(work);
            } finally {
                // Otherwise a failed task leaves the checker looping and close() waiting for it for ever.
                running.set(false);
            }
            checker.get(60, TimeUnit.SECONDS);
        }

        assertThat(violations).isEmpty();
        assertThat(checks.get()).isPositive();
        Counts end = counts(category);
        assertThat(end.available() + end.held() + end.sold()).isEqualTo(50);
    }

    @Test
    void confirmAndExpireAtTheSameInstantExactlyOneWins() throws Exception {
        UUID category = category(500);
        List<UUID> orders = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            UUID order = UUID.randomUUID();
            holds.hold(order, category, 1);
            orders.add(order);
        }
        clock.advance(Duration.ofMinutes(10));
        Collections.shuffle(orders, new Random(3));

        Map<UUID, ConfirmResult> answers = new ConcurrentHashMap<>();
        List<Task<Object>> work = new ArrayList<>();
        for (UUID order : orders) {
            work.add(() -> answers.put(order, holds.confirm(order)));
        }
        for (int i = 0; i < 4; i++) {
            work.add(sweeper::sweepAll);
        }
        runAtOnce(work);
        sweeper.sweepAll();

        int confirmed = 0;
        for (UUID order : orders) {
            HoldStatus status = holds.find(order).orElseThrow().status();
            if (answers.get(order) == ConfirmResult.CONFIRMED) {
                assertThat(status).isEqualTo(HoldStatus.CONFIRMED);
                confirmed++;
            } else {
                assertThat(answers.get(order)).isEqualTo(ConfirmResult.TOO_LATE);
                assertThat(status).isEqualTo(HoldStatus.EXPIRED);
            }
        }
        assertThat(counts(category)).isEqualTo(new Counts(500 - confirmed, 0, confirmed, 500));
        System.out.printf("confirm vs expire: %d confirmed, %d expired%n", confirmed, 500 - confirmed);
    }

    private interface Task<T> {
        T run() throws Exception;
    }

    private static <T> List<T> runAtOnce(List<Task<T>> tasks) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Task<T> task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.run();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            try {
                for (Future<T> future : futures) {
                    results.add(future.get(60, TimeUnit.SECONDS));
                }
            } finally {
                // Interrupts whatever is still stuck after a failure, so that close() returns.
                pool.shutdownNow();
            }
            return results;
        }
    }

    private static Optional<UUID> randomOrder(List<UUID> orders) {
        synchronized (orders) {
            if (orders.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(orders.get(ThreadLocalRandom.current().nextInt(orders.size())));
        }
    }
}
