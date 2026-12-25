package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** A ticket is listed at no more than its face value (the default cap), and is never listed and given away at once. */
class ListingTests extends TicketTestBase {

    @Test
    void aTicketCanBeListedUpToItsFaceValueAndTheListingIsPublic() {
        UUID ticket = ticketsOf("alice").getFirst();

        assertThat(list("alice", ticket, FACE_VALUE + 1)).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(ticketStatusOf(ticket)).isEqualTo("ACTIVE");
        MvcTestResult listed = list("alice", ticket, FACE_VALUE);

        assertThat(listed).hasStatus(HttpStatus.CREATED).bodyJson().extractingPath("$.listing.price").isEqualTo(150_000);
        assertThat(listed).bodyJson().extractingPath("$.maxResalePrice").isEqualTo(150_000);
        assertThat(mvc.get().uri("/events/" + EVENT + "/listings")).bodyJson().extractingPath("$[0].seat")
                .isEqualTo("Floor A1");
        assertThat(mvc.get().uri("/events/" + EVENT + "/listings")).bodyText().doesNotContain("alice");
        assertThat(mvc.get().uri("/events/" + UUID.randomUUID() + "/listings")).bodyJson()
                .extractingPath("$").isEqualTo(List.of());
    }

    @Test
    void cancellingAListingFreesTheTicket() {
        UUID ticket = ticketsOf("alice").getFirst();
        list("alice", ticket, 100_000);
        assertThat(postAs("alice", "/tickets/" + ticket + "/transfer", null)).hasStatus(HttpStatus.CONFLICT);
        assertThat(list("alice", ticket, 100_000)).hasStatus(HttpStatus.CONFLICT);
        assertThat(postAs("bob", "/tickets/" + ticket + "/listing/cancel", null)).hasStatus(HttpStatus.NOT_FOUND);

        assertThat(postAs("alice", "/tickets/" + ticket + "/listing/cancel", null)).hasStatusOk();

        assertThat(ticketStatusOf(ticket)).isEqualTo("ACTIVE");
        assertThat(mvc.get().uri("/events/" + EVENT + "/listings")).bodyJson().extractingPath("$").isEqualTo(List.of());
        assertThat(list("alice", ticket, 90_000)).hasStatus(HttpStatus.CREATED);
    }

    @Test
    void listingAndStartingATransferCannotBothWin() throws Exception {
        List<UUID> tickets = ticketsOf("alice");
        for (UUID ticket : List.of(tickets.getFirst(), tickets.getLast(), ticketsOf("alice").getFirst())) {
            Callable<Integer> listing = () -> list("alice", ticket, FACE_VALUE).getResponse().getStatus();
            Callable<Integer> transfer = () -> postAs("alice", "/tickets/" + ticket + "/transfer", null)
                    .getResponse().getStatus();

            List<Integer> statuses = together(List.of(listing, transfer));

            assertThat(statuses).isIn(List.of(201, 409), List.of(409, 201));
            assertThat(jdbc.sql("SELECT count(*) FROM listing WHERE ticket_id = :id AND status = 'LISTED'")
                    .param("id", ticket).query(Long.class).single())
                    .isEqualTo(ticketStatusOf(ticket).equals("LISTED") ? 1 : 0);
        }
    }

    /** A claim against the owner listing the same ticket: the listing only fits after the claim failed or before it. */
    @Test
    void aClaimAndAListingCannotBothWin() throws Exception {
        UUID ticket = ticketsOf("alice").getFirst();
        String code = read(postAs("alice", "/tickets/" + ticket + "/transfer", null), "$.claimCode");

        List<Integer> statuses = together(List.of(
                () -> postAs("bob", "/tickets/claim", "{\"code\":\"" + code + "\"}").getResponse().getStatus(),
                () -> list("alice", ticket, FACE_VALUE).getResponse().getStatus()));

        assertThat(statuses.getFirst()).isEqualTo(200);
        assertThat(statuses.getLast()).isIn(404, 409);
        assertThat(ownerOf(ticket)).isEqualTo("bob");
        assertThat(jdbc.sql("SELECT count(*) FROM listing").query(Long.class).single()).isZero();
    }

    private MvcTestResult list(String owner, UUID ticket, long price) {
        return postAs(owner, "/tickets/" + ticket + "/listing", "{\"price\":" + price + "}");
    }
}
