package io.github.felixsimbolon.rebut.contracts;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.HoldTickets;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Messages written before reserved seating can still be in Kafka or an outbox when the services are upgraded. */
class SeatFieldCompatibilityTests {

    private static final UUID ID = UUID.fromString("019b0000-0000-7000-8000-000000000001");

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void aHoldRequestWithoutSeatFieldsStillParses() {
        String old = """
                {"type":"HoldTickets","messageId":"%s","orderId":"%s","categoryId":"%s","quantity":2}
                """.formatted(ID, ID, ID);

        assertThat(json.readValue(old, InventoryCommand.class)).isEqualTo(new HoldTickets(ID, ID, ID, 2));
    }

    @Test
    void aTicketsHeldWithoutSeatLabelsStillParses() {
        String old = """
                {"type":"TicketsHeld","messageId":"%s","orderId":"%s","expiresAt":"2026-12-01T10:00:00Z","amount":300000}
                """.formatted(ID, ID);

        TicketsHeld held = (TicketsHeld) json.readValue(old, InventoryEvent.class);

        assertThat(held.seats()).isEmpty();
        assertThat(held).isEqualTo(new TicketsHeld(ID, ID, Instant.parse("2026-12-01T10:00:00Z"), 300_000L));
    }

    @Test
    void generalMessagesCarryNoSeatFields() {
        assertThat(json.writeValueAsString(new HoldTickets(ID, ID, ID, 2))).doesNotContain("seatIds", "together");
        assertThat(json.writeValueAsString(new TicketsHeld(ID, ID, Instant.EPOCH, 1))).doesNotContain("seats");
    }

    @Test
    void seatFieldsSurviveTheRoundTrip() {
        HoldTickets exact = new HoldTickets(ID, ID, ID, 1, List.of(ID), null);
        HoldTickets best = new HoldTickets(ID, ID, ID, 3, List.of(), false);
        TicketsHeld held = new TicketsHeld(ID, ID, Instant.EPOCH, 5, List.of("A1", "A2"));

        assertThat(json.readValue(json.writeValueAsString(exact), InventoryCommand.class)).isEqualTo(exact);
        assertThat(json.readValue(json.writeValueAsString(best), InventoryCommand.class)).isEqualTo(best);
        assertThat(json.readValue(json.writeValueAsString(held), InventoryEvent.class)).isEqualTo(held);
    }
}
