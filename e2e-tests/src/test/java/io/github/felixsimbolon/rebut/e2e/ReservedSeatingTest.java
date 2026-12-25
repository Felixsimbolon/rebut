package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Numbered seats over the whole stack. Consistency checks that no seat is ever sold twice. */
class ReservedSeatingTest extends E2eTest {

    private static final Pattern LABEL = Pattern.compile("([A-Z]+)(\\d+)");

    private record Placed(String buyerId, UUID orderId) {
    }

    @Test
    void aRushForTheSameFrontSeatsSellsEachSeatOnceAndTheOthersGetSeatsSideBySide() {
        int rows = 5;
        int perRow = 10;
        Api.Category category = Api.createReservedCategory(rows, perRow);
        List<UUID> front = new ArrayList<>();
        for (JsonNode seat : Api.seatMap(category)) {
            if (seat.path("row").asString().equals("A")) {
                front.add(UUID.fromString(seat.path("id").asString()));
            }
        }
        assertThat(front).as("seats of row A").hasSize(perRow);

        String run = UUID.randomUUID().toString().substring(0, 8);
        List<Callable<Placed>> fighters = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            String buyer = "seat-" + run + "-" + i;
            // Neighbouring buyers overlap in one seat, so locks are asked for in every order.
            List<UUID> wanted = List.of(front.get((i + 1) % perRow), front.get(i % perRow));
            fighters.add(() -> new Placed(buyer,
                    Api.placeSeats(buyer, "key-" + buyer, category.categoryId(), wanted)));
        }
        List<Callable<Placed>> best = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            String buyer = "best-" + run + "-" + i;
            best.add(() -> new Placed(buyer, Api.placeBest(buyer, "key-" + buyer, category.categoryId(), 2)));
        }
        List<Callable<Placed>> all = new ArrayList<>(fighters);
        all.addAll(best);
        List<Placed> placed = together(all);

        Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(
                category.categoryId(), rows * perRow, placed.size());

        List<String> reasons = Db.orders(category.categoryId()).stream().map(Db.OrderRow::failureReason).toList();
        assertThat(reasons).as("some buyers lost their seats to others").contains("SEATS_TAKEN");
        assertThat(outcome.grantedQuantity()).as("seats granted").isLessThanOrEqualTo(rows * perRow);
        int served = 0;
        for (Placed one : placed.subList(fighters.size(), placed.size())) {
            List<String> seats = seatsOf(one);
            if (!seats.isEmpty()) {
                assertSideBySide(seats);
                served++;
            }
        }
        assertThat(served).as("best-available buyers who got seats").isPositive();
        summary("reserved rush", "seats=" + rows * perRow + " buyers=" + placed.size() + " granted="
                + outcome.grantedQuantity() + " settled=" + sorted(outcome.settled()));
    }

    @Test
    void bestAvailableTellsNoRunOfNeighboursFromSoldOut() {
        Api.Category category = Api.createReservedCategory(1, 5);
        JsonNode map = Api.seatMap(category);
        String run = UUID.randomUUID().toString().substring(0, 8);
        String first = "mid-" + run;
        UUID middle = Api.placeSeats(first, "key-" + first, category.categoryId(),
                List.of(UUID.fromString(map.get(2).path("id").asString())));
        Api.awaitOrderStatus(middle, first, "HELD", Duration.ofSeconds(30));

        // Seats 1, 2, 4 and 5 are free: enough for three, but not three side by side.
        String three = "three-" + run;
        UUID apart = Api.placeBest(three, "key-" + three, category.categoryId(), 3);
        Api.awaitOrderStatus(apart, three, "FAILED", Duration.ofSeconds(30));
        assertThat(Api.getOrder(apart, three).path("failureReason").asString()).isEqualTo("NO_ADJACENT_SEATS");

        String two = "two-" + run;
        UUID pair = Api.placeBest(two, "key-" + two, category.categoryId(), 2);
        Api.awaitOrderStatus(pair, two, "HELD", Duration.ofSeconds(30));
        assertSideBySide(seatsOf(new Placed(two, pair)));

        String late = "late-" + run;
        UUID tooMany = Api.placeBest(late, "key-" + late, category.categoryId(), 3);
        Api.awaitOrderStatus(tooMany, late, "SOLD_OUT", Duration.ofSeconds(30));

        Consistency.assertSettledAndConsistent(category.categoryId(), 5, 4);
    }

    private static List<String> seatsOf(Placed placed) {
        List<String> labels = new ArrayList<>();
        for (JsonNode label : Api.getOrder(placed.orderId(), placed.buyerId()).path("seats")) {
            labels.add(label.asString());
        }
        return labels;
    }

    private static void assertSideBySide(List<String> labels) {
        List<Integer> numbers = new ArrayList<>();
        List<String> rows = new ArrayList<>();
        for (String label : labels) {
            Matcher seat = LABEL.matcher(label);
            assertThat(seat.matches()).as("seat label %s", label).isTrue();
            rows.add(seat.group(1));
            numbers.add(Integer.parseInt(seat.group(2)));
        }
        assertThat(rows.stream().distinct()).as("one row: %s", labels).hasSize(1);
        numbers.sort(null);
        assertThat(numbers.getLast() - numbers.getFirst()).as("neighbours: %s", labels).isEqualTo(numbers.size() - 1);
    }

    /** Every call on its own virtual thread, all let go at once; the results in the order of the calls. */
    private static List<Placed> together(List<Callable<Placed>> calls) {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Placed>> futures = calls.stream().map(call -> pool.submit(() -> {
                start.await();
                return call.call();
            })).toList();
            start.countDown();
            List<Placed> results = new ArrayList<>();
            for (Future<Placed> future : futures) {
                results.add(future.get());
            }
            return results;
        } catch (ExecutionException e) {
            throw new AssertionError("A buyer did not get an order accepted", e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting for the buyers", e);
        }
    }
}
