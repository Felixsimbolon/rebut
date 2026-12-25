package io.github.felixsimbolon.rebut.inventory.hold;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected.Reason;
import io.github.felixsimbolon.rebut.inventory.hold.Holds.ConfirmResult;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class SeatHoldTests extends HoldTestBase {

    @Autowired
    HoldSweeper sweeper;

    @Test
    void namedSeatsAreHeldAndTheCategoryRowIsLeftAlone() {
        UUID category = reservedCategory(2, 5);
        String before = categoryRowVersion(category);

        Hold hold = holds.hold(UUID.randomUUID(), category, 2, exact(category, "A2", "B1"));

        assertThat(hold.status()).isEqualTo(HoldStatus.HELD);
        assertThat(hold.seats()).containsExactly("A2", "B1");
        assertThat(available(category)).isEqualTo(8);
        assertThat(categoryRowVersion(category)).as("no write to the category row").isEqualTo(before);
        assertSeatsConsistent(category);
    }

    @Test
    void oneTakenSeatRejectsTheWholeRequestAndARepeatGetsTheSameAnswer() {
        UUID category = reservedCategory(1, 5);
        holds.hold(UUID.randomUUID(), category, 1, exact(category, "A3"));
        UUID order = UUID.randomUUID();

        Hold rejected = holds.hold(order, category, 2, exact(category, "A2", "A3"));
        Hold again = holds.hold(order, category, 2, exact(category, "A2", "A3"));

        assertThat(rejected.status()).isEqualTo(HoldStatus.REJECTED);
        assertThat(rejected.rejection()).isEqualTo(Reason.SEATS_TAKEN);
        assertThat(again).isEqualTo(rejected);
        assertThat(available(category)).isEqualTo(4);
        assertSeatsConsistent(category);
    }

    @Test
    void seatsTheCategoryDoesNotHaveAreInvalid() {
        UUID category = reservedCategory(1, 5);
        UUID other = reservedCategory(1, 5);
        UUID general = category(10);

        assertThat(holds.hold(UUID.randomUUID(), category, 1, exact(other, "A1")).rejection())
                .isEqualTo(Reason.INVALID_SEATS);
        assertThat(holds.hold(UUID.randomUUID(), general, 1, exact(other, "A1")).rejection())
                .isEqualTo(Reason.INVALID_SEATS);
        assertThat(available(category)).isEqualTo(5);
        assertThat(available(general)).isEqualTo(10);
    }

    @Test
    void bestAvailableTakesTheMiddleOfTheFrontRow() {
        UUID category = reservedCategory(3, 6);

        Hold hold = holds.hold(UUID.randomUUID(), category, 2);

        assertThat(hold.seats()).containsExactly("A3", "A4");
    }

    @Test
    void notEnoughSideBySideIsNotTheSameAsSoldOut() {
        UUID category = reservedCategory(1, 5);
        holds.hold(UUID.randomUUID(), category, 1, exact(category, "A3"));

        assertThat(holds.hold(UUID.randomUUID(), category, 3).rejection()).isEqualTo(Reason.NO_ADJACENT_SEATS);
        Hold apart = holds.hold(UUID.randomUUID(), category, 3, new SeatChoice(List.of(), false));
        assertThat(apart.status()).isEqualTo(HoldStatus.HELD);
        assertThat(apart.seats()).hasSize(3);
        assertThat(holds.hold(UUID.randomUUID(), category, 2).rejection()).isEqualTo(Reason.SOLD_OUT);
        assertSeatsConsistent(category);
    }

    @Test
    void confirmSellsTheSeatsAndReleaseAndExpiryFreeThem() {
        UUID category = reservedCategory(1, 6);
        UUID sold = UUID.randomUUID();
        UUID released = UUID.randomUUID();
        UUID expired = UUID.randomUUID();
        holds.hold(sold, category, 2, exact(category, "A1", "A2"));
        holds.hold(released, category, 2, exact(category, "A3", "A4"));
        holds.hold(expired, category, 2, exact(category, "A5", "A6"));

        holds.confirm(sold);
        holds.release(released);
        clock.advance(Duration.ofMinutes(10));
        sweeper.sweepAll();

        assertThat(seatStatuses(category)).containsExactly("SOLD", "SOLD", "AVAILABLE", "AVAILABLE", "AVAILABLE", "AVAILABLE");
        assertThat(available(category)).isEqualTo(4);
        assertSeatsConsistent(category);
    }

    @Test
    void buyersWantingOverlappingSeatsNeverDeadlockAndEachSeatHasOneWinner() throws Exception {
        UUID category = reservedCategory(1, 8);
        List<UUID> seats = new ArrayList<>();
        for (int number = 1; number <= 8; number++) {
            seats.add(seat(category, "A" + number));
        }
        Random random = new Random(11);
        List<Callable<Hold>> buyers = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            List<UUID> wanted = new ArrayList<>(seats);
            Collections.shuffle(wanted, random);
            List<UUID> two = List.copyOf(wanted.subList(0, 2));
            buyers.add(() -> holds.hold(UUID.randomUUID(), category, 2, new SeatChoice(two, true)));
        }

        // A deadlock would surface as an exception from one of these.
        List<Hold> results = runAtOnce(buyers);

        List<String> taken = results.stream().flatMap(hold -> hold.seats().stream()).toList();
        assertThat(taken).doesNotHaveDuplicates();
        assertThat(results).filteredOn(hold -> hold.status() == HoldStatus.REJECTED)
                .allSatisfy(hold -> assertThat(hold.rejection()).isEqualTo(Reason.SEATS_TAKEN));
        assertThat(available(category)).isEqualTo(8 - taken.size());
        assertSeatsConsistent(category);
    }

    @Test
    void buyersAfterTheSameTwoSeatsHaveExactlyOneWinner() throws Exception {
        UUID category = reservedCategory(1, 4);
        SeatChoice front = exact(category, "A2", "A3");
        List<Callable<Hold>> buyers = Collections.nCopies(50,
                () -> holds.hold(UUID.randomUUID(), category, 2, front));

        List<Hold> results = runAtOnce(buyers);

        assertThat(results).filteredOn(hold -> hold.status() == HoldStatus.HELD).hasSize(1);
        assertSeatsConsistent(category);
    }

    @Test
    void parallelBestAvailableBuyersSpreadOutAndAllSitSideBySide() throws Exception {
        UUID category = reservedCategory(5, 6);
        List<Callable<Hold>> buyers = Collections.nCopies(10, () -> holds.hold(UUID.randomUUID(), category, 2));

        List<Hold> results = runAtOnce(buyers);

        Set<String> taken = new HashSet<>();
        for (Hold hold : results) {
            assertThat(hold.status()).isEqualTo(HoldStatus.HELD);
            assertThat(hold.seats()).hasSize(2);
            String first = hold.seats().get(0);
            String second = hold.seats().get(1);
            assertThat(second.substring(0, 1)).as("same row: %s", hold.seats()).isEqualTo(first.substring(0, 1));
            assertThat(number(second) - number(first)).as("neighbours: %s", hold.seats()).isEqualTo(1);
            assertThat(taken.add(first) && taken.add(second)).as("seats taken once: %s", hold.seats()).isTrue();
        }
        assertSeatsConsistent(category);
    }

    @Test
    void theInvariantHoldsWhileHoldsConfirmsReleasesAndSweepsRunAtOnce() throws Exception {
        UUID category = reservedCategory(4, 10);
        List<UUID> seats = jdbc.sql("SELECT id FROM seat WHERE category_id = :id").param("id", category)
                .query(UUID.class).list();
        List<UUID> orders = Collections.synchronizedList(new ArrayList<>());
        Random random = new Random(23);
        List<Callable<Object>> work = new ArrayList<>();
        for (int i = 0; i < 1_000; i++) {
            int action = random.nextInt(10);
            int quantity = 1 + random.nextInt(4);
            int pick = random.nextInt(1_000_000);
            List<UUID> wanted = new ArrayList<>(seats);
            Collections.shuffle(wanted, random);
            List<UUID> named = List.copyOf(wanted.subList(0, quantity));
            work.add(() -> {
                UUID order = UUID.randomUUID();
                UUID earlier = orders.isEmpty() ? null : orders.get(pick % orders.size());
                switch (action) {
                    case 0, 1 -> orders.add(holds.hold(order, category, quantity, new SeatChoice(named, true)).orderId());
                    case 2, 3 -> orders.add(holds.hold(order, category, quantity).orderId());
                    case 4 -> orders.add(holds.hold(order, category, quantity, new SeatChoice(List.of(), false)).orderId());
                    case 5, 6 -> {
                        if (earlier != null) {
                            holds.confirm(earlier);
                        }
                    }
                    case 7, 8 -> {
                        if (earlier != null) {
                            holds.release(earlier);
                        }
                    }
                    default -> {
                        clock.advance(Duration.ofMinutes(3));
                        sweeper.sweepAll();
                    }
                }
                return null;
            });
        }

        runAtOnce(work);

        assertSeatsConsistent(category);
        Counts end = counts(category);
        assertThat(available(category) + end.held() + end.sold()).isEqualTo(40);
    }

    @Test
    void aConfirmAfterExpiryLeavesTheSeatsFree() {
        UUID category = reservedCategory(1, 2);
        UUID order = UUID.randomUUID();
        holds.hold(order, category, 2);
        clock.advance(Duration.ofMinutes(10));
        sweeper.sweepAll();

        assertThat(holds.confirm(order)).isEqualTo(ConfirmResult.TOO_LATE);
        assertThat(seatStatuses(category)).containsOnly("AVAILABLE");
    }

    private SeatChoice exact(UUID categoryId, String... labels) {
        List<UUID> ids = new ArrayList<>();
        for (String label : labels) {
            ids.add(seat(categoryId, label));
        }
        return new SeatChoice(ids, true);
    }

    private List<String> seatStatuses(UUID categoryId) {
        return jdbc.sql("SELECT status FROM seat WHERE category_id = :id ORDER BY row_label, number")
                .param("id", categoryId)
                .query(String.class)
                .list();
    }

    /** xmin changes with every update of the row, so it shows whether anything wrote to it. */
    private String categoryRowVersion(UUID categoryId) {
        return jdbc.sql("SELECT xmin::text FROM ticket_category WHERE id = :id").param("id", categoryId)
                .query(String.class).single();
    }

    private static int number(String label) {
        return Integer.parseInt(label.substring(1));
    }

    private static <T> List<T> runAtOnce(List<Callable<T>> tasks) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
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
}
