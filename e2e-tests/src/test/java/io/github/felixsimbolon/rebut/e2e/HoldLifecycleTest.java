package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HoldLifecycleTest extends E2eTest {

    @Test
    void unknownCategoryEndsFailed() {
        String buyer = "buyer-" + UUID.randomUUID();

        UUID orderId = Api.placeOrder(buyer, "key-" + UUID.randomUUID(), UUID.randomUUID(), 1);
        Api.awaitOrderStatus(orderId, buyer, "FAILED", Duration.ofSeconds(30));

        assertThat(Api.getOrder(orderId, buyer).path("failureReason").asString()).isEqualTo("UNKNOWN_CATEGORY");
        assertThat(Db.holdOfOrder(orderId)).as("hold for an order of an unknown category").isEmpty();
        summary("unknown category", "orderId=" + orderId + " status=FAILED failureReason=UNKNOWN_CATEGORY");
    }

    @Test
    void holdExpiresAndTicketsComeBack() {
        int total = 10;
        Api.Category category = Api.createCategory(total);
        String buyer = "buyer-" + UUID.randomUUID();

        UUID orderId = Api.placeOrder(buyer, "key-" + UUID.randomUUID(), category.categoryId(), 3);
        Api.awaitOrderStatus(orderId, buyer, "HELD", Duration.ofSeconds(30));
        assertThat(Api.getOrder(orderId, buyer).path("holdExpiresAt").isNull()).as("hold deadline is set").isFalse();
        assertThat(Api.availableTickets(category.eventId(), category.categoryId())).as("available while held")
                .isEqualTo(total - 3);

        long start = System.nanoTime();
        Api.awaitOrderStatus(orderId, buyer, "EXPIRED", Duration.ofSeconds(60));
        long expiredAfterSeconds = Duration.ofNanos(System.nanoTime() - start).toSeconds();
        await().atMost(Duration.ofSeconds(10)).until(
                () -> Api.availableTickets(category.eventId(), category.categoryId()) == total);

        Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(category.categoryId(), total, 1);
        summary("expiry", "HELD then EXPIRED " + expiredAfterSeconds + "s after HELD was seen, available back to "
                + total + " settled=" + sorted(outcome.settled()));
    }
}
