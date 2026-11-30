package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.ConfirmTooLate;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldExpired;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** The payment code of a held order: when it is given, what it shows, and when it can and cannot be paid. */
class PaymentCodeTests extends KafkaTestBase {

    private static final String CODE_SHAPE = "[0-9]{16}";

    private Instant expiresAt = Instant.now().plus(10, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MICROS);

    @Test
    void anOrderGetsItsCodeAndDeadlineWhenItIsHeldAndNotBefore() {
        UUID order = place("alice", "key-" + UUID.randomUUID(), 2);

        MvcTestResult pending = get(order, "alice");
        assertThat(pending).bodyJson().extractingPath("$.paymentCode").isNull();
        assertThat(pending).bodyJson().extractingPath("$.paymentExpiresAt").isNull();

        hold(order);

        MvcTestResult held = get(order, "alice");
        assertThat(held).bodyJson().extractingPath("$.status").isEqualTo("HELD");
        assertThat(held).bodyJson().extractingPath("$.paymentCode").asString().matches(CODE_SHAPE);
        assertThat(Instant.parse(jsonString(held, "$.paymentExpiresAt"))).isEqualTo(expiresAt);
        assertThat(Instant.parse(jsonString(held, "$.paymentExpiresAt")))
                .isEqualTo(Instant.parse(jsonString(held, "$.holdExpiresAt")));
    }

    @Test
    void everyHeldOrderHasItsOwnCodeAndItNeverChanges() {
        Set<String> codes = new HashSet<>();
        List<UUID> orders = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            UUID order = place("buyer-" + i, "key-" + UUID.randomUUID(), 1);
            hold(order);
            orders.add(order);
            codes.add(codeOf(order));
        }

        assertThat(codes).hasSize(25).allMatch(code -> code.matches(CODE_SHAPE));
        handled(new HoldExpired(UUID.randomUUID(), orders.getFirst()));
        assertThat(codeOf(orders.getFirst())).isIn(codes);
    }

    @Test
    void theDatabaseRefusesTwoOrdersWithTheSameCode() {
        UUID first = place("alice", "key-" + UUID.randomUUID(), 1);
        UUID second = place("bob", "key-" + UUID.randomUUID(), 1);
        hold(first);
        String taken = codeOf(first);
        hold(second);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("UPDATE orders SET payment_code = :code WHERE id = :id")
                .param("code", taken).param("id", second).update())
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
    }

    @Test
    void theCodeShowsTheAmountAndSummaryButNeverTheBuyer() {
        UUID order = heldOrder("alice-secret-id", 3);
        String code = codeOf(order);

        MvcTestResult result = lookup(code);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.paymentCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.orderId").isEqualTo(order.toString());
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("HELD");
        assertThat(result).bodyJson().extractingPath("$.amount").isEqualTo(300000);
        assertThat(result).bodyJson().extractingPath("$.categoryId").isEqualTo(CATEGORY.toString());
        assertThat(result).bodyJson().extractingPath("$.quantity").isEqualTo(3);
        assertThat(result).bodyJson().extractingPath("$.payable").isEqualTo(true);
        assertThat(Instant.parse(jsonString(result, "$.paymentExpiresAt"))).isEqualTo(expiresAt);
        assertThat(body(result)).doesNotContain("alice-secret-id").doesNotContain("buyer");
    }

    @Test
    void anUnknownOrMalformedCodeIsNotFound() {
        heldOrder("alice", 1);

        assertThat(lookup("0000000000000000")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(lookup("123")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(lookup("12345678901234567")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(lookup("abcdefghijklmnop")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(payByCode("0000000000000000", "key-1", "card-1")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(payByCode("not-a-code", "key-1", "card-1")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(count("outbox")).isEqualTo(1);
    }

    @Test
    void aCodeIsPayableOnlyWhileHeldAndBeforeTheDeadline() {
        UUID open = heldOrder("alice", 1);
        expiresAt = Instant.now().minusSeconds(30).truncatedTo(ChronoUnit.MICROS);
        UUID late = heldOrder("bob", 1);

        assertThat(lookup(codeOf(open))).bodyJson().extractingPath("$.payable").isEqualTo(true);
        MvcTestResult lateView = lookup(codeOf(late));
        assertThat(lateView).bodyJson().extractingPath("$.status").isEqualTo("HELD");
        assertThat(lateView).bodyJson().extractingPath("$.payable").isEqualTo(false);

        payByCode(codeOf(open), "key-1", "card-1");
        assertThat(lookup(codeOf(open))).bodyJson().extractingPath("$.payable").isEqualTo(false);
    }

    @Test
    void payingByCodeStartsTheSamePaymentAsPayingByOrderIdWithoutTheBuyerHeader() {
        UUID order = heldOrder("alice", 2);

        MvcTestResult result = payByCode(codeOf(order), "key-1", "tok_ok");

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        assertThat(result).bodyJson().extractingPath("$.orderId").isEqualTo(order.toString());
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("PAYING");
        assertThat(result.getResponse().getHeader("Location")).isEqualTo("/orders/" + order);
        assertThat(statusOf(order)).isEqualTo(OrderStatus.PAYING);
        assertThat(outboxTypes(order)).containsExactly("HoldTickets", "ChargePayment");
        assertThat(jdbc.sql("SELECT payload->>'paymentMethod' FROM outbox WHERE payload->>'type' = 'ChargePayment'")
                .query(String.class).single()).isEqualTo("tok_ok");
        assertThat(jdbc.sql("SELECT (payload->>'amount')::bigint FROM outbox WHERE payload->>'type' = 'ChargePayment'")
                .query(Long.class).single()).isEqualTo(200000L);
        assertThat(lookup(codeOf(order))).bodyJson().extractingPath("$.status").isEqualTo("PAYING");
    }

    @Test
    void repeatingTheSameKeyGetsTheFirstAnswerAndChargesOnce() {
        UUID order = heldOrder("alice", 1);
        String code = codeOf(order);

        MvcTestResult first = payByCode(code, "same-key", "tok_ok");
        MvcTestResult again = payByCode(code, "same-key", "tok_ok");

        assertThat(first).hasStatus(HttpStatus.ACCEPTED);
        assertThat(again).hasStatus(HttpStatus.ACCEPTED);
        assertThat(body(again)).isEqualTo(body(first));
        assertThat(outboxTypes(order)).containsExactly("HoldTickets", "ChargePayment");
    }

    @Test
    void anotherKeyOnAPaidCodeIsToldItIsAlreadyPaid() {
        UUID order = heldOrder("alice", 1);
        String code = codeOf(order);
        payByCode(code, "key-1", "tok_ok");

        MvcTestResult result = payByCode(code, "key-2", "tok_ok");

        assertThat(result).hasStatus(HttpStatus.GONE);
        assertThat(result).bodyJson().extractingPath("$.message").isEqualTo("This order is already paid");
        assertThat(outboxTypes(order)).containsExactly("HoldTickets", "ChargePayment");
    }

    @Test
    void anOrderPaidByIdIsAlreadyPaidForItsCode() {
        UUID order = heldOrder("alice", 1);
        mvc.post().uri("/orders/" + order + "/pay").header("X-Buyer-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON).content("{\"paymentMethod\":\"tok_ok\"}").exchange();

        MvcTestResult result = payByCode(codeOf(order), "key-1", "tok_ok");

        assertThat(result).hasStatus(HttpStatus.GONE);
        assertThat(result).bodyJson().extractingPath("$.message").isEqualTo("This order is already paid");
        assertThat(outboxTypes(order)).containsExactly("HoldTickets", "ChargePayment");
    }

    @Test
    void aCodePastItsDeadlineIsRefusedBeforeAnythingIsSentToTheBank() {
        expiresAt = Instant.now().minusSeconds(1).truncatedTo(ChronoUnit.MICROS);
        UUID order = heldOrder("alice", 1);

        MvcTestResult result = payByCode(codeOf(order), "key-1", "tok_ok");

        assertThat(result).hasStatus(HttpStatus.GONE);
        assertThat(result).bodyJson().extractingPath("$.message").isEqualTo("This payment code has expired");
        assertThat(statusOf(order)).isEqualTo(OrderStatus.HELD);
        assertThat(outboxTypes(order)).containsExactly("HoldTickets");
        assertThat(jdbc.sql("SELECT payment_method FROM orders WHERE id = :id").param("id", order)
                .query(String.class).optional()).isEmpty();
    }

    @Test
    void anExpiredOrderIsRefusedAsExpired() {
        UUID order = heldOrder("alice", 1);
        handled(new HoldExpired(UUID.randomUUID(), order));
        assertThat(statusOf(order)).isEqualTo(OrderStatus.EXPIRED);

        MvcTestResult result = payByCode(codeOf(order), "key-1", "tok_ok");

        assertThat(result).hasStatus(HttpStatus.GONE);
        assertThat(result).bodyJson().extractingPath("$.message").isEqualTo("This payment code has expired");
        assertThat(lookup(codeOf(order))).bodyJson().extractingPath("$.payable").isEqualTo(false);
        assertThat(outboxTypes(order)).containsExactly("HoldTickets");
    }

    @Test
    void aCancelledOrderIsRefusedAsCancelled() {
        UUID order = heldOrder("alice", 1);
        mvc.post().uri("/orders/" + order + "/cancel").header("X-Buyer-Id", "alice").exchange();

        MvcTestResult result = payByCode(codeOf(order), "key-1", "tok_ok");

        assertThat(result).hasStatus(HttpStatus.GONE);
        assertThat(result).bodyJson().extractingPath("$.message").isEqualTo("This order was cancelled");
        assertThat(outboxTypes(order)).containsExactly("HoldTickets", "ReleaseHold");
    }

    @Test
    void aFailedPaymentIsRefusedWithItsOwnMessage() {
        UUID order = heldOrder("alice", 1);
        String code = codeOf(order);
        payByCode(code, "key-1", "tok_declined");
        handled(new PaymentFailed(UUID.randomUUID(), order, PaymentFailed.Reason.DECLINED));
        assertThat(statusOf(order)).isEqualTo(OrderStatus.PAYMENT_FAILED);

        MvcTestResult result = payByCode(code, "key-2", "tok_ok");

        assertThat(result).hasStatus(HttpStatus.GONE);
        assertThat(result).bodyJson().extractingPath("$.message").asString().contains("failed");
    }

    @Test
    void aConfirmedOrderIsAlreadyPaidForItsCode() {
        UUID confirmed = heldOrder("alice", 1);
        payByCode(codeOf(confirmed), "key-1", "tok_ok");
        handled(new PaymentSucceeded(UUID.randomUUID(), confirmed));
        handled(new InventoryEvent.HoldConfirmed(UUID.randomUUID(), confirmed));
        assertThat(statusOf(confirmed)).isEqualTo(OrderStatus.CONFIRMED);

        assertThat(payByCode(codeOf(confirmed), "key-2", "tok_ok")).bodyJson().extractingPath("$.message")
                .isEqualTo("This order is already paid");
    }

    @Test
    void aBankSuccessThatRacesTheDeadlineStillEndsInARefund() {
        UUID order = heldOrder("alice", 1);
        assertThat(payByCode(codeOf(order), "key-1", "tok_ok")).hasStatus(HttpStatus.ACCEPTED);

        handled(new HoldExpired(UUID.randomUUID(), order));
        assertThat(statusOf(order)).isEqualTo(OrderStatus.EXPIRED);
        handled(new PaymentSucceeded(UUID.randomUUID(), order));
        handled(new ConfirmTooLate(UUID.randomUUID(), order));

        assertThat(statusOf(order)).isEqualTo(OrderStatus.REFUND_PENDING);
        assertThat(outboxTypes(order)).containsExactly("HoldTickets", "ChargePayment", "ConfirmHold", "RefundPayment");
    }

    @Test
    void payingByCodeAndByOrderIdAtTheSameTimeLeavesExactlyOneWinner() throws Exception {
        for (int round = 0; round < 20; round++) {
            UUID order = heldOrder("alice", 1);
            String code = codeOf(order);
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                Future<Integer> byCode = pool.submit(() -> {
                    start.await();
                    return payByCode(code, "key-" + UUID.randomUUID(), "card-by-code").getResponse().getStatus();
                });
                Future<Integer> byId = pool.submit(() -> {
                    start.await();
                    return mvc.post().uri("/orders/" + order + "/pay").header("X-Buyer-Id", "alice")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"paymentMethod\":\"card-by-id\"}")
                            .exchange().getResponse().getStatus();
                });
                start.countDown();
                int codeAnswer = byCode.get();
                int idAnswer = byId.get();

                String method = jdbc.sql("SELECT payment_method FROM orders WHERE id = :id").param("id", order)
                        .query(String.class).single();
                boolean codeWon = method.equals("card-by-code");
                // Paying by id again after losing returns the order as it is, as it always did; by code the loser is told it is paid.
                assertThat(codeAnswer).as("by code, round %d", round).isEqualTo(codeWon ? 202 : 410);
                assertThat(idAnswer).as("by id, round %d", round).isEqualTo(202);
                assertThat(statusOf(order)).isEqualTo(OrderStatus.PAYING);
                assertThat(outboxTypes(order)).as("one charge, round %d", round)
                        .containsExactly("HoldTickets", "ChargePayment");
            }
        }
    }

    @Test
    void twoDifferentKeysByCodeAtTheSameTimeLeaveOneWinnerAndTheSameKeyBothGetTheAnswer() throws Exception {
        for (int round = 0; round < 10; round++) {
            UUID order = heldOrder("alice", 1);
            String code = codeOf(order);
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                List<Future<Integer>> answers = new ArrayList<>();
                for (String key : List.of("key-a-" + round, "key-b-" + round)) {
                    answers.add(pool.submit(() -> {
                        start.await();
                        return payByCode(code, key, "tok_ok").getResponse().getStatus();
                    }));
                }
                start.countDown();
                List<Integer> statuses = List.of(answers.get(0).get(), answers.get(1).get());

                assertThat(statuses).as("round %d", round).containsExactlyInAnyOrder(202, 410);
                assertThat(outboxTypes(order)).containsExactly("HoldTickets", "ChargePayment");
            }
        }

        UUID order = heldOrder("alice", 1);
        String code = codeOf(order);
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            List<Future<Integer>> answers = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                answers.add(pool.submit(() -> {
                    start.await();
                    return payByCode(code, "one-key", "tok_ok").getResponse().getStatus();
                }));
            }
            start.countDown();
            assertThat(List.of(answers.get(0).get(), answers.get(1).get())).containsExactly(202, 202);
        }
        assertThat(outboxTypes(order)).containsExactly("HoldTickets", "ChargePayment");
    }

    private UUID heldOrder(String buyer, int quantity) {
        UUID order = place(buyer, "key-" + UUID.randomUUID(), quantity);
        hold(order);
        return order;
    }

    private void hold(UUID order) {
        publish(new TicketsHeld(UUID.randomUUID(), order, expiresAt, 100_000L * quantityOf(order)));
        awaitStatus(order, OrderStatus.HELD);
    }

    private int quantityOf(UUID order) {
        return jdbc.sql("SELECT quantity FROM orders WHERE id = :id").param("id", order).query(Integer.class).single();
    }

    private String codeOf(UUID order) {
        return jdbc.sql("SELECT payment_code FROM orders WHERE id = :id").param("id", order).query(String.class).single();
    }

    private MvcTestResult lookup(String code) {
        return mvc.get().uri("/payments/" + code).exchange();
    }

    /** No X-Buyer-Id: whoever holds the code may pay. */
    private MvcTestResult payByCode(String code, String key, String card) {
        return mvc.post().uri("/payments/" + code + "/pay")
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"card\":\"" + card + "\"}")
                .exchange();
    }

    private static String body(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static String jsonString(MvcTestResult result, String path) {
        return com.jayway.jsonpath.JsonPath.read(body(result), path);
    }

    /** The inbox row shows the listener processed the event, whatever it decided to do with it. */
    private void handled(InventoryEvent event) {
        long inbox = count("inbox");
        publish(event);
        await().atMost(Duration.ofSeconds(30)).until(() -> count("inbox") > inbox);
    }

    private void handled(PaymentEvent event) {
        long inbox = count("inbox");
        publish(event);
        await().atMost(Duration.ofSeconds(30)).until(() -> count("inbox") > inbox);
    }

    private List<String> outboxTypes(UUID order) {
        return jdbc.sql("SELECT payload->>'type' FROM outbox WHERE message_key = :key AND destination = 'KAFKA' ORDER BY id")
                .param("key", order.toString())
                .query(String.class)
                .list();
    }
}
