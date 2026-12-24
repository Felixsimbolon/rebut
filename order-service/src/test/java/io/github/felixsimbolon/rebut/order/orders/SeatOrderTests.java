package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected.Reason;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Orders for particular seats: what is asked of Inventory, what comes back and what a repeat means. */
class SeatOrderTests extends KafkaTestBase {

    private static final UUID A1 = UUID.fromString("00000000-0000-7000-8000-0000000000a1");
    private static final UUID A2 = UUID.fromString("00000000-0000-7000-8000-0000000000a2");

    @Test
    void theSeatsAskedForGoToInventory() {
        orderIdOf(placeSeats("key-1", "\"seatIds\":[\"" + A1 + "\",\"" + A2 + "\"]"));

        String payload = jdbc.sql("SELECT payload::text FROM outbox").query(String.class).single();
        assertThat(payload).contains("\"seatIds\": [\"" + A1 + "\", \"" + A2 + "\"]").contains("\"quantity\": 2");
    }

    @Test
    void theSeatLabelsAreStoredAndShownOnTheOrder() {
        UUID orderId = orderIdOf(placeSeats("key-1", "\"seatIds\":[\"" + A1 + "\",\"" + A2 + "\"]"));
        Instant expiresAt = Instant.now().plus(10, ChronoUnit.MINUTES);

        publish(new TicketsHeld(UUID.randomUUID(), orderId, expiresAt, 300_000L, List.of("Floor A1", "Floor A2")));
        awaitStatus(orderId, OrderStatus.HELD);

        assertThat(get(orderId, "alice")).bodyJson().extractingPath("$.seats").isEqualTo(List.of("Floor A1", "Floor A2"));
        assertThat(mvc.get().uri("/orders").header("X-Buyer-Id", "alice")).bodyJson()
                .extractingPath("$[0].seats").isEqualTo(List.of("Floor A1", "Floor A2"));
    }

    @Test
    void seatRejectionsEndTheOrderWithTheirReason() {
        for (Reason reason : List.of(Reason.SEATS_TAKEN, Reason.NO_ADJACENT_SEATS, Reason.INVALID_SEATS)) {
            UUID orderId = orderIdOf(placeSeats("key-" + reason, "\"quantity\":2,\"bestAvailable\":true"));

            publish(new HoldRejected(UUID.randomUUID(), orderId, reason));
            awaitStatus(orderId, OrderStatus.FAILED);

            assertThat(get(orderId, "alice")).bodyJson().extractingPath("$.failureReason").isEqualTo(reason.name());
        }
    }

    @Test
    void theSameKeyForOtherSeatsIsRefused() {
        UUID first = orderIdOf(placeSeats("key-1", "\"seatIds\":[\"" + A1 + "\",\"" + A2 + "\"]"));

        assertThat(orderIdOf(placeSeats("key-1", "\"seatIds\":[\"" + A2 + "\",\"" + A1 + "\"]"))).isEqualTo(first);
        assertThat(placeSeats("key-1", "\"seatIds\":[\"" + A1 + "\",\"" + UUID.randomUUID() + "\"]"))
                .hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(placeSeats("key-1", "\"quantity\":2")).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(count("outbox")).isEqualTo(1L);
    }

    private MvcTestResult placeSeats(String key, String fields) {
        return mvc.post().uri("/orders")
                .header("X-Buyer-Id", "alice")
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"categoryId\":\"" + CATEGORY + "\"," + fields + "}")
                .exchange();
    }
}
