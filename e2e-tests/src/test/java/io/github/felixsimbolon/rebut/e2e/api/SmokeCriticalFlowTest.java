package io.github.felixsimbolon.rebut.e2e.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The purchase that must never break: an event with a category, an order through the gateway, paid with the approved card. */
@Tag("system")
@Tag("smoke")
class SmokeCriticalFlowTest {

    @Test
    void orderIsHeldPaidAndConfirmed() {
        Rest.Category category = Rest.createCategory(10);

        String buyer = Rest.newBuyer();
        UUID orderId = Rest.acceptedOrder(buyer, category.categoryId(), 2);
        Rest.awaitStatus(buyer, orderId, "HELD");
        assertThat((Integer) Rest.order(buyer, orderId).path("amount")).isEqualTo(300_000);

        Rest.pay(buyer, orderId, "tok_ok").then().statusCode(202).body("orderId", equalTo(orderId.toString()));
        Rest.awaitStatus(buyer, orderId, "CONFIRMED");
    }
}
