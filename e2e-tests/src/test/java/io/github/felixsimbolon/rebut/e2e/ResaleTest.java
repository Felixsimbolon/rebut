package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Tickets after the sale: sent to someone else, or sold on. Every scenario ends with the shared check, which counts the
 * tickets, follows their owners and holds resale money to the same two rules: a buyer's money buys the ticket or comes
 * back, and the seller is paid once, after the ticket has moved.
 * <p>
 * The e2e stack shortens a resale reservation to 30 seconds (docker-compose.e2e.yml).
 */
class ResaleTest extends E2eTest {

    private static final long PRICE = 150_000;
    private static final Duration SAGA = Duration.ofSeconds(60);
    /** The reservation is 30 s; the sweeper runs every second. */
    private static final Duration EXPIRY = Duration.ofSeconds(60);
    /** Payment asks the bank again after at most 30 s. */
    private static final Duration AFTER_OUTAGE = Duration.ofSeconds(120);

    @BeforeAll
    static void paymentAndBankAreUp() {
        Stack.awaitHealthy(Stack.PAYMENT);
        Stack.awaitHealthy(Stack.BANK);
        Stack.awaitHealthy(Stack.NOTIFICATION);
    }

    @AfterEach
    void bankBackToNormal() {
        Api.bankMode("NORMAL");
    }

    @Test
    void aBoughtTicketIsSentWithAClaimCodeToOnePerson() {
        Api.Category category = Api.createCategory(10);
        String alice = buyer();
        String bo = buyer();
        UUID ticket = buyTicket(category, alice);

        Api.Answer started = Api.write(alice, "/tickets/" + ticket + "/transfer", null, null);
        assertThat(started.status()).as(started.body()).isEqualTo(201);
        String code = Api.JSON.readTree(started.body()).path("claimCode").asString();

        Api.Answer claimed = Api.write(bo, "/tickets/claim", Map.of("code", code), null);
        assertThat(claimed.status()).as(claimed.body()).isEqualTo(200);
        assertThat(Api.write(buyer(), "/tickets/claim", Map.of("code", code), null).status()).isEqualTo(404);

        assertThat(Api.tickets(alice)).isEmpty();
        assertThat(Api.tickets(bo)).hasSize(1);
        Consistency.assertSettledAndConsistent(category.categoryId(), 10, 1);
        summary("transfer", "ticket claimed once, the code is spent, one owner");
    }

    @Test
    void aListedTicketGoesToOneOfTwoBuyersAndTheSellerIsPaidOnceAfterwards() throws Exception {
        Api.Category category = Api.createCategory(10);
        String seller = buyer();
        String first = buyer();
        String second = buyer();
        UUID ticket = buyTicket(category, seller);
        assertThat(Api.write(seller, "/tickets/" + ticket + "/listing", Map.of("price", PRICE + 1), null).status())
                .as("a price above the face value").isEqualTo(422);
        UUID listing = list(seller, ticket);
        assertThat(Api.listings(category.eventId()).findValuesAsString("listingId")).containsExactly(listing.toString());

        CompletableFuture<Api.Answer> one = CompletableFuture.supplyAsync(() -> reserve(first, listing));
        CompletableFuture<Api.Answer> two = CompletableFuture.supplyAsync(() -> reserve(second, listing));
        List<Api.Answer> answers = List.of(one.get(150, TimeUnit.SECONDS), two.get(150, TimeUnit.SECONDS));
        assertThat(answers).extracting(Api.Answer::status).containsExactlyInAnyOrder(201, 409);
        String buyer = answers.getFirst().status() == 201 ? first : second;
        UUID resale = resaleId(answers.getFirst().status() == 201 ? answers.getFirst() : answers.getLast());

        pay(buyer, resale, "tok_ok");

        awaitResale(resale, buyer, "COMPLETED", SAGA);
        assertThat(Api.tickets(seller)).isEmpty();
        assertThat(Api.tickets(buyer)).hasSize(1);
        assertThat(Api.listings(category.eventId())).isEmpty();
        Consistency.assertSettledAndConsistent(category.categoryId(), 10, 1);
        summary("resale", "one of two buyers got the ticket, the seller was paid once and only after it moved");
    }

    @Test
    void moneyTakenDuringABankOutageCompletesTheResaleWhenTheTicketIsStillOnSale() throws Exception {
        Api.Category category = Api.createCategory(10);
        String seller = buyer();
        String buyer = buyer();
        UUID listing = list(seller, buyTicket(category, seller));
        UUID resale = resaleId(reserve(buyer, listing));

        takeMoneyThenLoseTheBank(buyer, resale);
        Api.bankMode("NORMAL");

        awaitResale(resale, buyer, "COMPLETED", AFTER_OUTAGE);
        assertThat(Api.tickets(buyer)).hasSize(1);
        Consistency.assertSettledAndConsistent(category.categoryId(), 10, 1);
        PaymentTest.closeBankCircuit();
        summary("resale outage", "money found after the reservation ran out, ticket still on sale: completed");
    }

    @Test
    void moneyTakenDuringABankOutageIsRefundedWhenTheSellerHasTakenTheTicketBack() throws Exception {
        Api.Category category = Api.createCategory(10);
        String seller = buyer();
        String buyer = buyer();
        UUID ticket = buyTicket(category, seller);
        UUID resale = resaleId(reserve(buyer, list(seller, ticket)));

        takeMoneyThenLoseTheBank(buyer, resale);
        Api.Answer cancelled = Api.write(seller, "/tickets/" + ticket + "/listing/cancel", null, null);
        assertThat(cancelled.status()).as(cancelled.body()).isEqualTo(200);
        Api.bankMode("NORMAL");

        awaitResale(resale, buyer, "REFUNDED", AFTER_OUTAGE);
        assertThat(Api.tickets(seller)).hasSize(1);
        assertThat(Api.tickets(buyer)).isEmpty();
        Consistency.assertSettledAndConsistent(category.categoryId(), 10, 1);
        PaymentTest.closeBankCircuit();
        summary("resale outage", "money found after the ticket was taken back: refunded, nobody paid out");
    }

    /** The bank takes the money and never answers, then stops answering at all until the reservation has run out. */
    private static void takeMoneyThenLoseTheBank(String buyer, UUID resale) {
        pay(buyer, resale, "tok_no_reply");
        await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100))
                .until(() -> "CHARGED".equals(Api.bankCharges().get(resale.toString())));
        Api.bankMode("DOWN");
        awaitResale(resale, buyer, "EXPIRED", EXPIRY);
    }

    private static String buyer() {
        return "buyer-" + UUID.randomUUID();
    }

    /** Buys one ticket and returns its id. */
    private static UUID buyTicket(Api.Category category, String buyer) {
        UUID order = Api.placeOrder(buyer, UUID.randomUUID().toString(), category.categoryId(), 1);
        Api.awaitOrderStatus(order, buyer, "HELD", Duration.ofSeconds(30));
        Api.pay(order, buyer, "tok_ok");
        Api.awaitOrderStatus(order, buyer, "CONFIRMED", Duration.ofSeconds(30));
        JsonNode tickets = Api.tickets(buyer);
        assertThat(tickets).hasSize(1);
        return UUID.fromString(tickets.get(0).path("ticketId").asString());
    }

    private static UUID list(String seller, UUID ticket) {
        Api.Answer listed = Api.write(seller, "/tickets/" + ticket + "/listing", Map.of("price", PRICE), null);
        assertThat(listed.status()).as(listed.body()).isEqualTo(201);
        return UUID.fromString(Api.JSON.readTree(listed.body()).path("listing").path("listingId").asString());
    }

    private static Api.Answer reserve(String buyer, UUID listing) {
        return Api.write(buyer, "/listings/" + listing + "/reserve", null, UUID.randomUUID().toString());
    }

    private static UUID resaleId(Api.Answer reserved) {
        assertThat(reserved.status()).as(reserved.body()).isEqualTo(201);
        return UUID.fromString(Api.JSON.readTree(reserved.body()).path("resaleId").asString());
    }

    private static void pay(String buyer, UUID resale, String card) {
        Api.Answer paid = Api.write(buyer, "/resales/" + resale + "/pay", Map.of("paymentMethod", card), null);
        assertThat(paid.status()).as(paid.body()).isEqualTo(202);
    }

    private static void awaitResale(UUID resale, String buyer, String status, Duration timeout) {
        await().atMost(timeout).pollInterval(Duration.ofSeconds(1))
                .until(() -> status.equals(Api.resale(resale, buyer).path("status").asString()));
    }
}
