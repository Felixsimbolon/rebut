package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class RushTest extends E2eTest {

    @Test
    void rushNeverSellsMoreThanTheTotal() {
        int total = 50;
        Api.Category category = Api.createCategory(total);

        List<Rush.Placed> placed;
        try (Rush rush = new Rush(category.categoryId(), 150, 42)) {
            rush.release();
            placed = rush.awaitAll();
        }

        assertThat(placed.stream().map(Rush.Placed::orderId).collect(Collectors.toSet()))
                .as("one order per buyer").hasSize(placed.size());
        Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(category.categoryId(), total, placed.size());

        assertThat(outcome.settled().getOrDefault("SOLD_OUT", 0L)).as("sold out orders").isGreaterThan(0);
        assertThat(outcome.grantedQuantity()).as("tickets granted").isLessThanOrEqualTo(total);
        summary("rush", "total=" + total + " buyers=" + placed.size()
                + " afterAccepted=" + sorted(outcome.afterAccepted())
                + " granted=" + outcome.grantedQuantity() + " settled=" + sorted(outcome.settled()));
    }

    @Test
    void sameBuyerAndKeyTwiceGivesOneOrderAndOneHold() {
        Api.Category category = Api.createCategory(10);
        String buyer = "buyer-" + UUID.randomUUID();
        String key = "key-" + UUID.randomUUID();

        UUID first = Api.placeOrder(buyer, key, category.categoryId(), 2);
        UUID second = Api.placeOrder(buyer, key, category.categoryId(), 2);

        assertThat(second).as("order id of the repeated request").isEqualTo(first);
        assertThat(Db.countOrdersByBuyerKey(buyer, key)).as("order rows for the buyer and key").isEqualTo(1);
        Api.awaitOrderStatus(first, buyer, "HELD", Duration.ofSeconds(30));
        assertThat(Db.holds(category.categoryId())).as("hold rows in the category").hasSize(1);

        Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(category.categoryId(), 10, 1);
        summary("repeat", "orderId=" + first + " orderRows=1 holdRows=1 settled=" + sorted(outcome.settled()));
    }
}
