package io.github.felixsimbolon.rebut.inventory.hold;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.ConfirmHold;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.HoldTickets;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.ReleaseHold;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.ConfirmTooLate;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldConfirmed;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldExpired;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldRejected.Reason;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Commands go in through Kafka and replies come out through Kafka, as Order will see them. */
class CommandListenerTests extends HoldTestBase {

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    ConsumerFactory<String, String> consumerFactory;

    @Autowired
    JsonMapper json;

    @Autowired
    HoldSweeper sweeper;

    Consumer<String, String> events;
    final List<InventoryEvent> received = new ArrayList<>();

    @BeforeEach
    void listenToEvents() {
        events = consumerFactory.createConsumer("test-" + UUID.randomUUID(), null);
        events.subscribe(List.of(Topics.INVENTORY_EVENTS));
    }

    @AfterEach
    void stopListening() {
        events.close();
    }

    @Test
    void holdCommandIsAnsweredWithTicketsHeld() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();

        send(new HoldTickets(UUID.randomUUID(), order, category, 2));

        TicketsHeld held = (TicketsHeld) awaitEventFor(order);
        assertThat(held.expiresAt()).isEqualTo(holds.find(order).orElseThrow().expiresAt());
        assertThat(held.amount()).isEqualTo(2 * 150_000L);
        assertThat(available(category)).isEqualTo(8);
    }

    @Test
    void aPriceChangeAppliesToHoldsPlacedAfterIt() {
        UUID category = category(10);
        UUID before = UUID.randomUUID();
        UUID after = UUID.randomUUID();

        send(new HoldTickets(UUID.randomUUID(), before, category, 2));
        assertThat(((TicketsHeld) awaitEventFor(before)).amount()).isEqualTo(2 * 150_000L);
        catalog.updateCategory(category, null, 200_000L, null);
        send(new HoldTickets(UUID.randomUUID(), after, category, 2));

        assertThat(((TicketsHeld) awaitEventFor(after)).amount()).isEqualTo(2 * 200_000L);
    }

    /** The relay sends a traceparent header, which a record made without one never exercises. */
    @Test
    void aCommandWithATraceparentHeaderIsHandled() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();
        var record = new ProducerRecord<>(Topics.INVENTORY_COMMANDS, order.toString(), json.writerFor(InventoryCommand.class)
                .writeValueAsString(new HoldTickets(UUID.randomUUID(), order, category, 2)));
        record.headers().add("traceparent",
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01".getBytes(StandardCharsets.UTF_8));

        kafka.send(record);

        assertThat(awaitEventFor(order)).isInstanceOf(TicketsHeld.class);
        assertThat(available(category)).isEqualTo(8);
    }

    @Test
    void theSameCommandDeliveredTwiceIsHandledOnce() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();
        HoldTickets command = new HoldTickets(UUID.randomUUID(), order, category, 2);

        send(command);
        send(command);
        awaitEventFor(order);

        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            poll();
            assertThat(received.stream().filter(e -> e.orderId().equals(order))).hasSize(1);
        });
        assertThat(available(category)).isEqualTo(8);
        assertThat(inboxSize()).isEqualTo(1);
    }

    @Test
    void notEnoughTicketsIsAnsweredWithSoldOut() {
        UUID category = category(1);
        UUID order = UUID.randomUUID();

        send(new HoldTickets(UUID.randomUUID(), order, category, 2));

        assertThat(awaitEventFor(order)).isInstanceOfSatisfying(HoldRejected.class,
                rejected -> assertThat(rejected.reason()).isEqualTo(Reason.SOLD_OUT));
    }

    @Test
    void unknownCategoryAndBadQuantityAreRejectedWithoutTouchingStock() {
        UUID category = category(10);
        UUID unknownCategoryOrder = UUID.randomUUID();
        UUID badQuantityOrder = UUID.randomUUID();

        send(new HoldTickets(UUID.randomUUID(), unknownCategoryOrder, UUID.randomUUID(), 1));
        send(new HoldTickets(UUID.randomUUID(), badQuantityOrder, category, 9));

        assertThat(awaitEventFor(unknownCategoryOrder)).isInstanceOfSatisfying(HoldRejected.class,
                rejected -> assertThat(rejected.reason()).isEqualTo(Reason.UNKNOWN_CATEGORY));
        assertThat(awaitEventFor(badQuantityOrder)).isInstanceOfSatisfying(HoldRejected.class,
                rejected -> assertThat(rejected.reason()).isEqualTo(Reason.INVALID_QUANTITY));
        assertThat(available(category)).isEqualTo(10);
    }

    @Test
    void namedSeatsAreAnsweredWithTheirLabelsAndTakenOnesWithSeatsTaken() {
        UUID category = reservedCategory(1, 4);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        List<UUID> seats = List.of(seat(category, "A2"), seat(category, "A3"));

        send(new HoldTickets(UUID.randomUUID(), first, category, 2, seats, null));
        TicketsHeld held = (TicketsHeld) awaitEventFor(first);
        send(new HoldTickets(UUID.randomUUID(), second, category, 2, seats, null));

        assertThat(held.seats()).containsExactly("A2", "A3");
        assertThat(held.amount()).isEqualTo(2 * 150_000L);
        assertThat(awaitEventFor(second)).isInstanceOfSatisfying(HoldRejected.class,
                rejected -> assertThat(rejected.reason()).isEqualTo(Reason.SEATS_TAKEN));
    }

    @Test
    void aRepeatedOrDoubledSeatListIsRejected() {
        UUID category = reservedCategory(1, 4);
        UUID doubled = UUID.randomUUID();
        UUID tooFew = UUID.randomUUID();
        UUID seat = seat(category, "A1");

        send(new HoldTickets(UUID.randomUUID(), doubled, category, 2, List.of(seat, seat), null));
        send(new HoldTickets(UUID.randomUUID(), tooFew, category, 2, List.of(seat), null));

        assertThat(awaitEventFor(doubled)).isInstanceOfSatisfying(HoldRejected.class,
                rejected -> assertThat(rejected.reason()).isEqualTo(Reason.INVALID_SEATS));
        assertThat(awaitEventFor(tooFew)).isInstanceOfSatisfying(HoldRejected.class,
                rejected -> assertThat(rejected.reason()).isEqualTo(Reason.INVALID_QUANTITY));
        assertThat(available(category)).isEqualTo(4);
    }

    @Test
    void sweeperAnnouncesEachExpiredHold() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();
        holds.hold(order, category, 2);
        clock.advance(Duration.ofMinutes(10));

        sweeper.sweepAll();

        assertThat(awaitEventFor(order)).isInstanceOf(HoldExpired.class);
    }

    @Test
    void confirmIsAnsweredWithHoldConfirmed() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();
        holds.hold(order, category, 2);

        send(new ConfirmHold(UUID.randomUUID(), order));

        assertThat(awaitEventFor(order)).isInstanceOf(HoldConfirmed.class);
        assertThat(counts(category)).isEqualTo(new Counts(8, 0, 2, 10));
    }

    @Test
    void confirmAfterTheHoldExpiredIsAnsweredWithTooLate() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();
        holds.hold(order, category, 2);
        clock.advance(Duration.ofMinutes(10));
        sweeper.sweepAll();
        awaitEventFor(order);
        received.clear();

        send(new ConfirmHold(UUID.randomUUID(), order));

        assertThat(awaitEventFor(order)).isInstanceOf(ConfirmTooLate.class);
        assertThat(counts(category)).isEqualTo(new Counts(10, 0, 0, 10));
    }

    @Test
    void releaseGivesTicketsBackWithoutAnAnswer() {
        UUID category = category(10);
        UUID order = UUID.randomUUID();
        holds.hold(order, category, 2);

        send(new ReleaseHold(UUID.randomUUID(), order));

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(available(category)).isEqualTo(10));
        assertThat(holds.find(order).orElseThrow().status()).isEqualTo(HoldStatus.RELEASED);
        await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            poll();
            assertThat(received.stream().filter(e -> e.orderId().equals(order))).isEmpty();
        });
    }

    @Test
    void unreadableCommandEndsUpOnTheDeadLetterTopic() {
        String garbage = "{\"type\":\"NoSuchCommand\"}";
        kafka.send(Topics.INVENTORY_COMMANDS, "not-an-order", garbage);

        try (Consumer<String, String> deadLetters = consumerFactory.createConsumer("test-" + UUID.randomUUID(), null)) {
            deadLetters.subscribe(List.of(Topics.INVENTORY_COMMANDS + ".dlt"));
            List<String> parked = new ArrayList<>();
            await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                deadLetters.poll(Duration.ofMillis(200)).forEach(r -> parked.add(r.value()));
                assertThat(parked).contains(garbage);
            });
        }
    }

    private void send(InventoryCommand command) {
        kafka.send(Topics.INVENTORY_COMMANDS, command.orderId().toString(),
                json.writerFor(InventoryCommand.class).writeValueAsString(command));
    }

    private InventoryEvent awaitEventFor(UUID orderId) {
        await().atMost(Duration.ofSeconds(20)).until(() -> {
            poll();
            return received.stream().anyMatch(e -> e.orderId().equals(orderId));
        });
        return received.stream().filter(e -> e.orderId().equals(orderId)).findFirst().orElseThrow();
    }

    private void poll() {
        for (ConsumerRecord<String, String> record : events.poll(Duration.ofMillis(200))) {
            received.add(json.readValue(record.value(), InventoryEvent.class));
        }
    }

    private int inboxSize() {
        return jdbc.sql("SELECT count(*) FROM inbox").query(Integer.class).single();
    }
}
