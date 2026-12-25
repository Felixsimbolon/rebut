package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentRefunded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentUnknown;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PayoutCompleted;
import io.github.felixsimbolon.rebut.contracts.payment.Purpose;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** The resale saga: reserve, pay, move the ticket, then pay the seller once; each test feeds Payment's events. */
class ResaleFlowTests extends TicketTestBase {

    private static final long PRICE = 120_000L;

    @Test
    void theSellerIsPaidOnlyAfterTheBuyerHasTheTicket() {
        UUID ticket = ticketsOf("alice").getFirst();
        UUID resale = reserved("bob", list("alice", ticket));

        assertThat(pay("bob", resale)).hasStatus(HttpStatus.ACCEPTED).bodyJson().extractingPath("$.status")
                .isEqualTo("PAYING");
        assertThat(commands(resale)).containsExactly("ChargePayment RESALE");
        assertThat(ownerOf(ticket)).isEqualTo("alice");

        publish(new PaymentSucceeded(UUID.randomUUID(), resale, Purpose.RESALE));
        awaitResale(resale, "PAYOUT_PENDING");
        assertThat(ownerOf(ticket)).isEqualTo("bob");
        assertThat(ticketStatusOf(ticket)).isEqualTo("ACTIVE");
        assertThat(commands(resale)).containsExactly("ChargePayment RESALE", "PayoutSeller");
        assertThat(payload(resale, "PayoutSeller", "payee")).isEqualTo("alice");
        assertThat(payload(resale, "PayoutSeller", "amount")).isEqualTo(String.valueOf(PRICE));
        assertThat(notified(resale)).containsExactly("RESALE_BOUGHT bob");

        publish(new PayoutCompleted(UUID.randomUUID(), resale));
        awaitResale(resale, "COMPLETED");
        assertThat(notified(resale)).containsExactly("RESALE_BOUGHT bob", "RESALE_SOLD alice");
    }

    @Test
    void repeatedPaymentAndPayoutEventsMoveTheTicketAndPayTheSellerOnce() {
        UUID ticket = ticketsOf("alice").getFirst();
        UUID resale = reserved("bob", list("alice", ticket));
        pay("bob", resale);
        UUID succeeded = UUID.randomUUID();
        publish(new PaymentSucceeded(succeeded, resale, Purpose.RESALE));
        publish(new PaymentSucceeded(succeeded, resale, Purpose.RESALE));
        publish(new PaymentSucceeded(UUID.randomUUID(), resale, Purpose.RESALE));
        publish(new PayoutCompleted(UUID.randomUUID(), resale));
        UUID last = UUID.randomUUID();
        publish(new PayoutCompleted(last, resale));
        awaitHandled(last);

        assertThat(statusOfResale(resale)).isEqualTo("COMPLETED");
        assertThat(commands(resale)).containsExactly("ChargePayment RESALE", "PayoutSeller");
        assertThat(notified(resale)).containsExactly("RESALE_BOUGHT bob", "RESALE_SOLD alice");
        assertThat(jdbc.sql("SELECT count(*) FROM ticket_transfer WHERE reason = 'RESALE'").query(Long.class).single())
                .isEqualTo(1);
    }

    @Test
    void aDeclinedPaymentPutsTheListingBackOnSale() {
        UUID ticket = ticketsOf("alice").getFirst();
        UUID listing = list("alice", ticket);
        UUID resale = reserved("bob", listing);
        pay("bob", resale);
        publish(new PaymentUnknown(UUID.randomUUID(), resale, Purpose.RESALE));
        awaitResale(resale, "PAYMENT_CHECKING");

        publish(new PaymentFailed(UUID.randomUUID(), resale, PaymentFailed.Reason.DECLINED, Purpose.RESALE));

        awaitResale(resale, "PAYMENT_FAILED");
        assertThat(listingStatus(listing)).isEqualTo("LISTED");
        assertThat(ownerOf(ticket)).isEqualTo("alice");
        assertThat(reserve("carol", listing, "key-carol")).hasStatus(HttpStatus.CREATED);
    }

    @Test
    void anUnpaidReservationRunsOutAndTheListingIsForSaleAgain() {
        UUID listing = list("alice", ticketsOf("alice").getFirst());
        UUID resale = reserved("bob", listing);

        runOut(resale);

        awaitResale(resale, "EXPIRED");
        assertThat(listingStatus(listing)).isEqualTo("LISTED");
        assertThat(pay("bob", resale)).hasStatus(HttpStatus.CONFLICT);
        assertThat(commands(resale)).isEmpty();
    }

    @Test
    void moneyThatArrivesAfterTheTicketWentToSomeoneElseIsRefunded() {
        UUID ticket = ticketsOf("alice").getFirst();
        UUID listing = list("alice", ticket);
        UUID late = reserved("bob", listing);
        pay("bob", late);
        runOut(late);
        awaitResale(late, "EXPIRED");
        UUID winner = reserved("carol", listing);
        pay("carol", winner);
        publish(new PaymentSucceeded(UUID.randomUUID(), winner, Purpose.RESALE));
        awaitResale(winner, "PAYOUT_PENDING");

        publish(new PaymentSucceeded(UUID.randomUUID(), late, Purpose.RESALE));

        awaitResale(late, "REFUND_PENDING");
        assertThat(commands(late)).containsExactly("ChargePayment RESALE", "RefundPayment RESALE");
        assertThat(ownerOf(ticket)).isEqualTo("carol");
        publish(new PaymentRefunded(UUID.randomUUID(), late, Purpose.RESALE));
        awaitResale(late, "REFUNDED");
    }

    @Test
    void lateMoneyStillBuysAListingThatNobodyElseTook() {
        UUID ticket = ticketsOf("alice").getFirst();
        UUID resale = reserved("bob", list("alice", ticket));
        pay("bob", resale);
        runOut(resale);
        awaitResale(resale, "EXPIRED");

        publish(new PaymentSucceeded(UUID.randomUUID(), resale, Purpose.RESALE));

        awaitResale(resale, "PAYOUT_PENDING");
        assertThat(ownerOf(ticket)).isEqualTo("bob");
    }

    @Test
    void lateMoneyForAListingTheSellerTookBackIsRefunded() {
        UUID ticket = ticketsOf("alice").getFirst();
        UUID resale = reserved("bob", list("alice", ticket));
        pay("bob", resale);
        runOut(resale);
        awaitResale(resale, "EXPIRED");
        assertThat(postAs("alice", "/tickets/" + ticket + "/listing/cancel", null)).hasStatusOk();

        publish(new PaymentSucceeded(UUID.randomUUID(), resale, Purpose.RESALE));

        awaitResale(resale, "REFUND_PENDING");
        assertThat(ownerOf(ticket)).isEqualTo("alice");
    }

    @Test
    void ofTwoBuyersOfOneListingOneGetsIt() throws Exception {
        List<UUID> tickets = ticketsOf("alice");
        for (UUID ticket : List.of(tickets.getFirst(), tickets.getLast(), ticketsOf("alice").getFirst())) {
            UUID listing = list("alice", ticket);

            Callable<Integer> bob = () -> reserve("bob", listing, "bob-" + listing).getResponse().getStatus();
            Callable<Integer> carol = () -> reserve("carol", listing, "carol-" + listing).getResponse().getStatus();
            List<Integer> statuses = together(List.of(bob, carol));

            assertThat(statuses).containsExactlyInAnyOrder(201, 409);
            assertThat(jdbc.sql("SELECT count(*) FROM resale_purchase WHERE listing_id = :id").param("id", listing)
                    .query(Long.class).single()).isEqualTo(1);
        }
    }

    @Test
    void theSellerCannotBuyAndARepeatedRequestGetsTheSamePurchase() {
        UUID ticket = ticketsOf("alice").getFirst();
        UUID listing = list("alice", ticket);
        assertThat(reserve("alice", listing, "key-own")).hasStatus(HttpStatus.CONFLICT);

        UUID first = UUID.fromString(read(reserve("bob", listing, "key-1"), "$.resaleId"));
        MvcTestResult again = reserve("bob", listing, "key-1");

        assertThat(again).hasStatusOk().bodyJson().extractingPath("$.resaleId").isEqualTo(first.toString());
        assertThat(reserve("bob", UUID.randomUUID(), "key-1")).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(getAs("carol", "/resales/" + first)).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(postAs("alice", "/tickets/" + ticket + "/listing/cancel", null)).hasStatus(HttpStatus.CONFLICT);
        assertThat(getAs("alice", "/tickets")).bodyJson().extractingPath("$[0].listing.reserved").isEqualTo(true);
    }

    private UUID list(String seller, UUID ticket) {
        MvcTestResult listed = postAs(seller, "/tickets/" + ticket + "/listing", "{\"price\":" + PRICE + "}");
        assertThat(listed).hasStatus(HttpStatus.CREATED);
        return UUID.fromString(read(listed, "$.listing.listingId"));
    }

    private MvcTestResult reserve(String buyer, UUID listing, String key) {
        return mvc.post().uri("/listings/" + listing + "/reserve")
                .header("X-Buyer-Id", buyer)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .exchange();
    }

    private UUID reserved(String buyer, UUID listing) {
        MvcTestResult result = reserve(buyer, listing, "key-" + UUID.randomUUID());
        assertThat(result).hasStatus(HttpStatus.CREATED);
        return UUID.fromString(read(result, "$.resaleId"));
    }

    private MvcTestResult pay(String buyer, UUID resale) {
        return postAs(buyer, "/resales/" + resale + "/pay", "{\"paymentMethod\":\"tok_ok\"}");
    }

    /** As if the reservation had been made long enough ago; the sweeper does the rest. */
    private void runOut(UUID resale) {
        jdbc.sql("UPDATE resale_purchase SET reserved_until = now() - interval '1 second' WHERE id = :id")
                .param("id", resale)
                .update();
    }

    private String statusOfResale(UUID resale) {
        return jdbc.sql("SELECT status FROM resale_purchase WHERE id = :id").param("id", resale).query(String.class)
                .single();
    }

    private void awaitResale(UUID resale, String status) {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(statusOfResale(resale)).isEqualTo(status));
    }

    private void awaitHandled(UUID messageId) {
        await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.sql("SELECT count(*) FROM inbox WHERE message_id = :id")
                .param("id", messageId).query(Long.class).single() == 1);
    }

    private String listingStatus(UUID listing) {
        return jdbc.sql("SELECT status FROM listing WHERE id = :id").param("id", listing).query(String.class).single();
    }

    /** The commands sent to Payment for this purchase, with the purpose where the command has one. */
    private List<String> commands(UUID resale) {
        return jdbc.sql("""
                        SELECT concat_ws(' ', payload->>'type', payload->>'purpose') FROM outbox
                        WHERE destination = 'KAFKA' AND message_key = :key ORDER BY id
                        """)
                .param("key", resale.toString())
                .query(String.class)
                .list();
    }

    private String payload(UUID resale, String type, String field) {
        return jdbc.sql("SELECT payload->>:field FROM outbox WHERE message_key = :key AND payload->>'type' = :type")
                .param("field", field)
                .param("key", resale.toString())
                .param("type", type)
                .query(String.class)
                .single();
    }

    private List<String> notified(UUID resale) {
        return jdbc.sql("""
                        SELECT concat_ws(' ', payload->>'kind', payload->>'buyerId') FROM outbox
                        WHERE destination = 'RABBIT' AND message_key = :key ORDER BY id
                        """)
                .param("key", resale.toString())
                .query(String.class)
                .list();
    }
}
