package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldConfirmed;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Tickets come out of confirmed orders once, and move to another buyer only through a claim code. */
class TransferTests extends TicketTestBase {

    @Test
    void aConfirmedOrderHasOneTicketPerSeatAtItsFaceValue() {
        confirmedOrder("alice");

        MvcTestResult mine = getAs("alice", "/tickets");

        assertThat(mine).bodyJson().extractingPath("$[*].seat").isEqualTo(List.of("Floor A1", "Floor A2"));
        assertThat(mine).bodyJson().extractingPath("$[*].status").isEqualTo(List.of("ACTIVE", "ACTIVE"));
        assertThat(mine).bodyJson().extractingPath("$[0].faceValue").isEqualTo(150_000);
        assertThat(mine).bodyJson().extractingPath("$[0].eventId").isEqualTo(EVENT.toString());
        assertThat(jdbc.sql("SELECT count(*) FROM ticket_transfer WHERE reason = 'ISSUED' AND to_owner = 'alice'")
                .query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void aRepeatedConfirmationIssuesNoMoreTickets() {
        UUID order = confirmedOrder("alice");
        UUID repeat = UUID.randomUUID();

        UUID last = UUID.randomUUID();

        publish(new HoldConfirmed(repeat, order));
        publish(new HoldConfirmed(repeat, order));
        publish(new HoldConfirmed(last, order));
        // Same topic and key, so the repeats have been read once the last one has.
        await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.sql("SELECT count(*) FROM inbox WHERE message_id = :id")
                .param("id", last).query(Long.class).single() == 1);

        assertThat(count("ticket")).isEqualTo(2);
    }

    @Test
    void theClaimerBecomesTheOwnerAndOnlyTheHashOfTheCodeIsStored() {
        UUID ticket = ticketsOf("alice").getFirst();

        MvcTestResult started = postAs("alice", "/tickets/" + ticket + "/transfer", null);
        assertThat(started).hasStatus(HttpStatus.CREATED);
        String code = read(started, "$.claimCode");
        assertThat(code).matches("[2-9A-Z]{4}(-[2-9A-Z]{4}){3}");
        assertThat(jdbc.sql("SELECT claim_code_hash FROM ticket WHERE id = :id").param("id", ticket)
                .query(String.class).single()).hasSize(64).doesNotContain(code.replace("-", ""));
        assertThat(ticketStatusOf(ticket)).isEqualTo("TRANSFER_PENDING");

        // Typed by hand: lower case, no hyphens.
        assertThat(postAs("bob", "/tickets/claim", "{\"code\":\"" + code.replace("-", "").toLowerCase()
                + "\",\"email\":\"bob@example.com\"}")).hasStatusOk();
        assertThat(jdbc.sql("""
                        SELECT payload->>'buyerId' || ' ' || (payload->>'email') FROM outbox
                        WHERE destination = 'RABBIT' AND payload->>'kind' = 'TRANSFER_RECEIVED'
                        """).query(String.class).single()).isEqualTo("bob bob@example.com");

        assertThat(ownerOf(ticket)).isEqualTo("bob");
        assertThat(ticketStatusOf(ticket)).isEqualTo("ACTIVE");
        assertThat(getAs("alice", "/tickets")).bodyJson().extractingPath("$.length()").isEqualTo(1);
        assertThat(getAs("bob", "/tickets")).bodyJson().extractingPath("$[0].ticketId").isEqualTo(ticket.toString());
        assertThat(claim("carol", code)).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void ofTwoClaimersOneGetsTheTicket() throws Exception {
        UUID ticket = ticketsOf("alice").getFirst();
        String code = startTransfer("alice", ticket);

        List<Integer> statuses = together(List.of(claimStatus("bob", code), claimStatus("carol", code)));

        assertThat(statuses).containsExactlyInAnyOrder(200, 404);
        assertThat(ownerOf(ticket)).isIn("bob", "carol");
        assertThat(jdbc.sql("SELECT count(*) FROM ticket_transfer WHERE reason = 'TRANSFER'").query(Long.class).single())
                .isEqualTo(1);
    }

    @Test
    void aClaimAndACancelCannotBothWin() throws Exception {
        List<UUID> tickets = ticketsOf("alice");
        for (UUID ticket : List.of(tickets.getFirst(), tickets.getLast(), ticketsOf("alice").getFirst())) {
            String code = startTransfer("alice", ticket);

            List<Integer> statuses = together(List.of(claimStatus("bob", code),
                    () -> postAs("alice", "/tickets/" + ticket + "/transfer/cancel", null).getResponse().getStatus()));

            if (statuses.getFirst() == 200) {
                assertThat(statuses.getLast()).isIn(404, 409);
                assertThat(ownerOf(ticket)).isEqualTo("bob");
            } else {
                assertThat(statuses.getLast()).isEqualTo(200);
                assertThat(ownerOf(ticket)).isEqualTo("alice");
            }
            assertThat(ticketStatusOf(ticket)).isEqualTo("ACTIVE");
        }
    }

    @Test
    void aCancelledCodeIsDeadAndAnExpiredOneGivesTheTicketBack() {
        UUID ticket = ticketsOf("alice").getFirst();
        String cancelled = startTransfer("alice", ticket);
        assertThat(postAs("alice", "/tickets/" + ticket + "/transfer/cancel", null)).hasStatusOk();
        assertThat(claim("bob", cancelled)).hasStatus(HttpStatus.NOT_FOUND);

        String expired = startTransfer("alice", ticket);
        jdbc.sql("UPDATE ticket SET claim_expires_at = now() - interval '1 second' WHERE id = :id")
                .param("id", ticket).update();

        assertThat(claim("bob", expired)).hasStatus(HttpStatus.NOT_FOUND);
        await().atMost(Duration.ofSeconds(30)).until(() -> ticketStatusOf(ticket).equals("ACTIVE"));
        assertThat(ownerOf(ticket)).isEqualTo("alice");
    }

    @Test
    void onlyTheOwnerCanStartATransferAndOnlyOneAtATime() {
        UUID ticket = ticketsOf("alice").getFirst();

        assertThat(postAs("bob", "/tickets/" + ticket + "/transfer", null)).hasStatus(HttpStatus.NOT_FOUND);
        String code = startTransfer("alice", ticket);
        assertThat(postAs("alice", "/tickets/" + ticket + "/transfer", null)).hasStatus(HttpStatus.CONFLICT);
        assertThat(claim("alice", code)).hasStatus(HttpStatus.CONFLICT);
        assertThat(postAs("bob", "/tickets/" + ticket + "/transfer/cancel", null)).hasStatus(HttpStatus.NOT_FOUND);
    }

    private String startTransfer(String owner, UUID ticket) {
        MvcTestResult started = postAs(owner, "/tickets/" + ticket + "/transfer", null);
        assertThat(started).hasStatus(HttpStatus.CREATED);
        return read(started, "$.claimCode");
    }

    private MvcTestResult claim(String claimer, String code) {
        return postAs(claimer, "/tickets/claim", "{\"code\":\"" + code + "\"}");
    }

    private Callable<Integer> claimStatus(String claimer, String code) {
        return () -> claim(claimer, code).getResponse().getStatus();
    }
}
