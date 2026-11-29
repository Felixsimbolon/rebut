package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class OrderApiTests extends OrderTestBase {

    @Test
    void placingAnOrderIsAcceptedAndQueuesOneHoldRequest() {
        MvcTestResult result = post("alice", "key-1", 2);

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        UUID orderId = orderIdOf(result);
        assertThat(result).headers().hasValue("Location", "/orders/" + orderId);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("PENDING");

        assertThat(count("outbox")).isEqualTo(1L);
        var outbox = jdbc.sql("SELECT topic, message_key, payload::text AS payload FROM outbox").query().singleRow();
        assertThat(outbox.get("topic")).isEqualTo("inventory.commands");
        assertThat(outbox.get("message_key")).isEqualTo(orderId.toString());
        assertThat((String) outbox.get("payload")).satisfies(payload -> {
            assertThat(payload).contains("\"type\": \"HoldTickets\"");
            assertThat(payload).contains("\"orderId\": \"" + orderId + "\"");
            assertThat(payload).contains("\"categoryId\": \"" + CATEGORY + "\"");
            assertThat(payload).contains("\"quantity\": 2");
            assertThat(payload).contains("\"messageId\"");
        });
    }

    @Test
    void repeatingTheSameRequestGivesTheSameOrderAndQueuesNothingNew() {
        UUID first = place("alice", "key-1", 2);
        MvcTestResult repeat = post("alice", "key-1", 2);

        assertThat(repeat).hasStatus(HttpStatus.ACCEPTED);
        assertThat(orderIdOf(repeat)).isEqualTo(first);
        assertThat(count("orders")).isEqualTo(1L);
        assertThat(count("outbox")).isEqualTo(1L);
    }

    @Test
    void repeatReportsTheCurrentStatus() {
        UUID orderId = place("alice", "key-1", 2);
        jdbc.sql("UPDATE orders SET status = 'SOLD_OUT' WHERE id = :id").param("id", orderId).update();

        MvcTestResult repeat = post("alice", "key-1", 2);

        assertThat(repeat).hasStatus(HttpStatus.ACCEPTED);
        assertThat(repeat).bodyJson().extractingPath("$.status").isEqualTo("SOLD_OUT");
    }

    @Test
    void sameKeyWithADifferentRequestIsRefused() {
        place("alice", "key-1", 2);

        assertThat(post("alice", "key-1", 3)).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(count("outbox")).isEqualTo(1L);
    }

    @Test
    void keysBelongToTheBuyer() {
        UUID alices = place("alice", "key-1", 2);
        UUID bobs = place("bob", "key-1", 2);

        assertThat(bobs).isNotEqualTo(alices);
        assertThat(count("orders")).isEqualTo(2L);
    }

    @Test
    void quantityOutsideTheLimitIsRejected() {
        assertThat(post("alice", "key-0", 0)).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(post("alice", "key-5", 5)).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(post("alice", "key-4", 4)).hasStatus(HttpStatus.ACCEPTED);
        assertThat(count("orders")).isEqualTo(1L);
    }

    @Test
    void missingHeadersOrCategoryAreRejected() {
        String body = "{\"categoryId\":\"" + CATEGORY + "\",\"quantity\":1}";

        assertThat(mvc.post().uri("/orders").header("Idempotency-Key", "k")
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange())
                .hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(mvc.post().uri("/orders").header("X-Buyer-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange())
                .hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(mvc.post().uri("/orders").header("X-Buyer-Id", "alice").header("Idempotency-Key", "k")
                .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":1}").exchange())
                .hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(count("orders")).isEqualTo(0L);
    }

    @Test
    void buyerCanReadTheirOrder() {
        UUID orderId = place("alice", "key-1", 2);

        MvcTestResult result = get(orderId, "alice");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.orderId").isEqualTo(orderId.toString());
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("PENDING");
        assertThat(result).bodyJson().extractingPath("$.categoryId").isEqualTo(CATEGORY.toString());
        assertThat(result).bodyJson().extractingPath("$.quantity").isEqualTo(2);
    }

    @Test
    void aBuyerSeesOnlyTheirOwnOrdersNewestFirst() {
        UUID first = place("alice", "key-1", 1);
        place("bob", "key-b", 3);
        UUID second = place("alice", "key-2", 2);

        MvcTestResult result = list("alice");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.length()").isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$[0].orderId").isEqualTo(second.toString());
        assertThat(result).bodyJson().extractingPath("$[0].quantity").isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$[0].status").isEqualTo("PENDING");
        assertThat(result).bodyJson().extractingPath("$[1].orderId").isEqualTo(first.toString());
    }

    @Test
    void aBuyerWithNoOrdersGetsAnEmptyList() {
        place("bob", "key-b", 3);

        MvcTestResult result = list("alice");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.length()").isEqualTo(0);
    }

    @Test
    void theListStopsAtFiftyOrders() {
        for (int i = 0; i < 55; i++) {
            place("alice", "key-" + i, 1);
        }

        MvcTestResult result = list("alice");

        assertThat(result).bodyJson().extractingPath("$.length()").isEqualTo(50);
        assertThat(result).bodyJson().extractingPath("$[0].orderId")
                .isEqualTo(jdbc.sql("SELECT id FROM orders WHERE buyer_id = 'alice' ORDER BY created_at DESC, id DESC LIMIT 1")
                        .query(UUID.class).single().toString());
    }

    @Test
    void theListNeedsABuyerId() {
        assertThat(mvc.get().uri("/orders").exchange()).hasStatus(HttpStatus.BAD_REQUEST);
    }

    private MvcTestResult list(String buyer) {
        return mvc.get().uri("/orders").header("X-Buyer-Id", buyer).exchange();
    }

    @Test
    void anotherBuyerOrAnUnknownIdGetsNotFound() {
        UUID orderId = place("alice", "key-1", 2);

        assertThat(get(orderId, "bob")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(get(UUID.randomUUID(), "alice")).hasStatus(HttpStatus.NOT_FOUND);
    }
}
