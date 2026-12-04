package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * One scenario per row of the "what can go differently" table that involves money. Every scenario ends
 * with the shared check, which includes promise 3: the bank keeps money only for confirmed orders.
 */
class PaymentTest extends E2eTest {

    private static final Duration HOLD = Duration.ofSeconds(30);
    private static final Duration CIRCUIT_CLOSE_LIMIT = Duration.ofSeconds(120);
    private static final Set<String> SETTLED = Set.of("CONFIRMED", "PAYMENT_FAILED", "EXPIRED", "REFUNDED");

    @BeforeAll
    static void paymentAndBankAreUp() {
        Stack.awaitHealthy(Stack.PAYMENT);
        Stack.awaitHealthy(Stack.BANK);
    }

    @AfterEach
    void everythingBackToNormal() {
        Api.bankMode("NORMAL");
        Stack.start("payment-service");
        Stack.awaitHealthy(Stack.PAYMENT);
    }

    @Test
    void paidOrderIsConfirmed() {
        Api.Category category = Api.createCategory(10);
        Held held = holdTickets(category, 2);

        Api.pay(held.orderId(), held.buyer(), "tok_ok");

        Api.awaitOrderStatus(held.orderId(), held.buyer(), "CONFIRMED", Duration.ofSeconds(30));
        Consistency.assertSettledAndConsistent(category.categoryId(), 10, 1);
        assertThat(Db.counters(category.categoryId()).confirmed()).isEqualTo(2);
        summary("paid", "order CONFIRMED, 2 of 10 tickets sold, bank charged once");
    }

    @Test
    void declinedPaymentReleasesTheTicketsAtOnce() {
        Api.Category category = Api.createCategory(10);
        Held held = holdTickets(category, 2);

        Api.pay(held.orderId(), held.buyer(), "tok_decline");

        Api.awaitOrderStatus(held.orderId(), held.buyer(), "PAYMENT_FAILED", Duration.ofSeconds(30));
        // Well before the 30 second hold would have run out.
        await().atMost(Duration.ofSeconds(10))
                .until(() -> Api.availableTickets(category.eventId(), category.categoryId()) == 10);
        Consistency.assertSettledAndConsistent(category.categoryId(), 10, 1);
        summary("declined", "order PAYMENT_FAILED, tickets back before the hold ran out");
    }

    @Test
    void chargeWithoutAnAnswerIsFoundAndConfirmed() {
        Api.Category category = Api.createCategory(10);
        Held held = holdTickets(category, 1);

        Api.pay(held.orderId(), held.buyer(), "tok_no_reply");

        Api.awaitOrderStatus(held.orderId(), held.buyer(), "CONFIRMED", Duration.ofSeconds(60));
        Consistency.assertSettledAndConsistent(category.categoryId(), 10, 1);
        summary("no reply", "bank took the money without answering; order CONFIRMED");
    }

    @Test
    void bankDownUntilTheDeadlineEndsExpiredWithoutMoney() throws Exception {
        Api.Category category = Api.createCategory(10);
        Held held = holdTickets(category, 1);
        Api.bankMode("DOWN");

        Api.pay(held.orderId(), held.buyer(), "tok_ok");
        Api.awaitOrderStatus(held.orderId(), held.buyer(), "EXPIRED", HOLD.plusSeconds(30));
        Api.bankMode("NORMAL");

        Consistency.assertSettledAndConsistent(category.categoryId(), 10, 1);
        closeBankCircuit();
        summary("bank down", "order EXPIRED, no charge at the bank, tickets back, circuit closed again");
    }

    @Test
    void paymentThatSucceedsAfterTheTicketsWereReleasedIsRefunded() {
        Api.Category category = Api.createCategory(10);
        Held held = holdTickets(category, 1);
        // Starts 3 s before the deadline; the bank takes 5 s, so the money arrives after the hold expired.
        sleepUntil(held.expiresAt().minusSeconds(3));

        Api.pay(held.orderId(), held.buyer(), "tok_slow");

        Api.awaitOrderStatus(held.orderId(), held.buyer(), "REFUNDED", Duration.ofSeconds(120));
        Consistency.assertSettledAndConsistent(category.categoryId(), 10, 1);
        summary("late success", "charge landed after the hold expired; order REFUNDED");
    }

    @Test
    void payingTwiceAtOnceChargesOnce() throws Exception {
        Api.Category category = Api.createCategory(10);
        Held held = holdTickets(category, 2);

        List<Callable<?>> requests = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            requests.add(() -> Api.pay(held.orderId(), held.buyer(), "tok_ok"));
        }
        runAtOnce(requests);

        Api.awaitOrderStatus(held.orderId(), held.buyer(), "CONFIRMED", Duration.ofSeconds(30));
        Consistency.assertSettledAndConsistent(category.categoryId(), 10, 1);
        summary("pay twice", "8 pay requests at once, one charge, order CONFIRMED");
    }

    @Test
    void paymentKilledMidFlowNeverKeepsMoneyWithoutTickets() throws Exception {
        int total = 100;
        Api.Category category = Api.createCategory(total);
        // Held at once: one after the other, 40 holds come close to the 30 second hold, and an order that expires before it is paid answers 409.
        List<Callable<Held>> holds = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            holds.add(() -> holdTickets(category, 1));
        }
        List<Held> orders = new ArrayList<>();
        try (ExecutorService holdPool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Future<Held> held : holdPool.invokeAll(holds)) {
                orders.add(held.get());
            }
        }

        Future<?> payments;
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<?>> requests = new ArrayList<>();
            // Half the charges take 5 s at the bank, so some are in the middle of the call when Payment dies.
            for (int i = 0; i < orders.size(); i++) {
                Held held = orders.get(i);
                String method = i % 2 == 0 ? "tok_ok" : "tok_slow";
                requests.add(() -> Api.pay(held.orderId(), held.buyer(), method));
            }
            payments = pool.submit(() -> {
                runAtOnce(requests);
                return null;
            });
            // Kill only once the bank has started charging, otherwise the crash proves nothing about money.
            await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(100))
                    .until(() -> bankRecords(orders).size() >= 10);
            long start = System.nanoTime();
            Stack.kill("payment-service");
            sleep(Duration.ofSeconds(5));
            Stack.start("payment-service");
            Stack.awaitHealthy(Stack.PAYMENT);
            payments.get();
            long downSeconds = Duration.ofNanos(System.nanoTime() - start).toSeconds();

            Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(category.categoryId(), total, orders.size());
            Map<String, Long> bank = bankRecords(orders).values().stream()
                    .collect(Collectors.groupingBy(status -> status, TreeMap::new, Collectors.counting()));
            assertThat(bank).as("charges the bank recorded for these orders").isNotEmpty();
            summary("kill payment", "orders=" + orders.size() + " downAndRecovered=" + downSeconds
                    + "s settled=" + sorted(outcome.settled()) + " bank=" + bank);
        }
    }

    private record Held(UUID orderId, String buyer, Instant expiresAt) {
    }

    /**
     * Waiting only takes the breaker from open to half open; it closes after enough trial calls succeed, and an idle
     * stack makes none. So paid orders make them, or the next test to pay meets a breaker that refuses its charges.
     */
    private static void closeBankCircuit() throws Exception {
        Api.Category category = Api.createCategory(500);
        Instant giveUp = Instant.now().plus(CIRCUIT_CLOSE_LIMIT);
        String state = Api.bankCircuitState();
        while (!state.equals("closed")) {
            if (Instant.now().isAfter(giveUp)) {
                throw new AssertionError("Payment's bank circuit breaker is still " + state + " after paying orders for "
                        + CIRCUIT_CLOSE_LIMIT + "; the next test to pay would have charges refused");
            }
            List<Callable<?>> orders = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                orders.add(() -> {
                    Held held = holdTickets(category, 1);
                    Api.pay(held.orderId(), held.buyer(), "tok_ok");
                    await().atMost(HOLD.plusSeconds(60)).pollInterval(Duration.ofMillis(500)).until(() ->
                            SETTLED.contains(Api.getOrder(held.orderId(), held.buyer()).path("status").asString()));
                    return null;
                });
            }
            runAtOnce(orders);
            state = Api.bankCircuitState();
        }
    }

    /** The bank's records for these orders, by order id. */
    private static Map<String, String> bankRecords(List<Held> orders) {
        Set<String> ids = orders.stream().map(held -> held.orderId().toString()).collect(Collectors.toSet());
        Map<String, String> records = new HashMap<>(Api.bankCharges());
        records.keySet().retainAll(ids);
        return records;
    }

    private static Held holdTickets(Api.Category category, int quantity) {
        String buyer = "buyer-" + UUID.randomUUID();
        UUID orderId = Api.placeOrder(buyer, UUID.randomUUID().toString(), category.categoryId(), quantity);
        Api.awaitOrderStatus(orderId, buyer, "HELD", Duration.ofSeconds(30));
        Instant expiresAt = Instant.parse(Api.getOrder(orderId, buyer).path("holdExpiresAt").asString());
        return new Held(orderId, buyer, expiresAt);
    }

    private static void runAtOnce(List<Callable<?>> tasks) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Callable<?> task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        }
    }

    private static void sleepUntil(Instant moment) {
        Duration wait = Duration.between(Instant.now(), moment);
        if (!wait.isNegative()) {
            sleep(wait);
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
