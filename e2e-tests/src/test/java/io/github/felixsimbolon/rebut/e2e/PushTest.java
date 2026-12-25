package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Changes reach the buyer on an open stream: order statuses through Order's publish and the gateway's subscription,
 * queue places through the gateway's read of the room at each tick.
 */
class PushTest extends E2eTest {

    /**
     * Shorter than gateway.stream.quiet-reread (30 s): the gateway reads the order again only after that much silence,
     * so a status that arrives within this was pushed.
     */
    private static final Duration PUSHED = Duration.ofSeconds(20);

    @BeforeAll
    static void paymentAndBankAreUp() {
        Stack.awaitHealthy(Stack.PAYMENT);
        Stack.awaitHealthy(Stack.BANK);
    }

    @Test
    void theQueueStreamReportsAdmissionWithoutPolling() {
        Api.Category category = Api.createCategory(50);
        UUID eventId = category.eventId();
        Api.openRoom(eventId, 2, Duration.ofSeconds(60), Duration.ofSeconds(30));
        try {
            List<String> buyers = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                buyers.add("buyer-queue-push-" + i + "-" + UUID.randomUUID());
                Api.join(eventId, buyers.getLast());
            }
            String last = buyers.getLast();

            try (EventStream stream = EventStream.open("/events/" + eventId + "/queue/me/stream", last)) {
                String token = stream.awaitStatus("ADMITTED", PUSHED).path("admissionToken").asString();
                assertThat(stream.endsWithin(Duration.ofSeconds(5))).as("closed after admission").isTrue();

                UUID orderId = Api.placeOrder(last, "key-" + last, category.categoryId(), 1, token);
                Api.awaitOrderStatus(orderId, last, "HELD", PUSHED);
            }
        } finally {
            Api.closeRoom(eventId);
        }
        summary("queue stream", "ADMITTED pushed to a buyer who never polled, and the token placed an order");
    }

    @Test
    void theOrderStreamFollowsAnOrderToConfirmedWithoutPolling() {
        Api.Category category = Api.createCategory(10);
        String buyer = "buyer-push-" + UUID.randomUUID();
        UUID orderId = Api.placeOrder(buyer, "key-" + buyer, category.categoryId(), 2);

        try (EventStream stream = EventStream.open("/orders/" + orderId + "/stream", buyer)) {
            stream.awaitStatus("HELD", PUSHED);
            Api.pay(orderId, buyer, "tok_ok");
            stream.awaitStatus("CONFIRMED", PUSHED);
            assertThat(stream.endsWithin(Duration.ofSeconds(5))).as("closed after the last status").isTrue();
        }
        Consistency.assertSettledAndConsistent(category.categoryId(), 10, 1);
        summary("order stream", "HELD and CONFIRMED pushed, stream closed by the gateway");
    }
}
