package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Status changes reach the buyer on an open stream, through Order's publish and the gateway's subscription. */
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
