package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** What the store and its admin pages need from the backend: listing, editing and cancelling. */
class StorefrontTest extends E2eTest {

    @BeforeAll
    static void paymentAndBankAreUp() {
        Stack.awaitHealthy(Stack.PAYMENT);
        Stack.awaitHealthy(Stack.BANK);
    }

    @Test
    void theEventListShowsTheNewestEventFirst() {
        Api.Category older = Api.createCategory(5);
        Api.Category newer = Api.createCategory(5);

        List<String> ids = new ArrayList<>();
        Api.listEvents().forEach(event -> ids.add(event.path("id").asString()));

        assertThat(ids).contains(older.eventId().toString(), newer.eventId().toString());
        assertThat(ids.indexOf(newer.eventId().toString())).isLessThan(ids.indexOf(older.eventId().toString()));
        JsonNode first = Api.listEvents().get(0);
        assertThat(first.path("name").asString()).isNotBlank();
        assertThat(first.path("createdAt").asString()).isNotBlank();
    }

    @Test
    void anEventKeepsItsDetailsThroughTheGatewayAndAPatchChangesOnlyWhatItCarries() throws IOException {
        UUID plain = Api.createCategory(5).eventId();
        JsonNode bare = Api.readEvent(plain);
        assertThat(bare.path("name").asString()).startsWith("e2e-");
        assertThat(bare.path("venue").isNull()).isTrue();
        assertThat(bare.path("startsAt").isNull()).isTrue();

        UUID event = Api.createEvent(Map.of("name", "e2e-details-" + UUID.randomUUID(), "venue", "Gedung Kesenian",
                "city", "Jakarta", "startsAt", "2027-03-01T19:00:00Z", "description", "An evening of jazz."));
        JsonNode read = Api.readEvent(event);
        assertThat(read.path("id").asString()).isEqualTo(event.toString());
        assertThat(read.path("venue").asString()).isEqualTo("Gedung Kesenian");
        assertThat(read.path("city").asString()).isEqualTo("Jakarta");
        assertThat(read.path("startsAt").asString()).isEqualTo("2027-03-01T19:00:00Z");
        assertThat(read.path("description").asString()).isEqualTo("An evening of jazz.");
        assertThat(read.path("createdAt").asString()).isNotBlank();

        assertThat(Api.editEvent(event, "{\"city\":\"Bandung\",\"description\":null}").status()).isEqualTo(200);
        JsonNode edited = Api.readEvent(event);
        assertThat(edited.path("city").asString()).isEqualTo("Bandung");
        assertThat(edited.path("venue").asString()).isEqualTo("Gedung Kesenian");
        assertThat(edited.path("description").isNull()).isTrue();
        assertThat(edited.path("startsAt").asString()).isEqualTo("2027-03-01T19:00:00Z");

        JsonNode listed = null;
        for (JsonNode candidate : Api.listEvents()) {
            if (event.toString().equals(candidate.path("id").asString())) {
                listed = candidate;
            }
        }
        assertThat(listed).isNotNull();
        assertThat(listed.path("city").asString()).isEqualTo("Bandung");

        assertThat(Api.editEvent(event, "{\"name\":null}").status()).isEqualTo(400);
        assertThat(Api.readEventOnce(UUID.randomUUID()).status()).isEqualTo(404);
    }

    @Test
    void aCategoryTotalMovesAvailableAndNeverCutsIntoHeldTickets() throws IOException {
        Api.Category category = Api.createCategory(10);
        Held held = holdTickets(category, 3);
        assertThat(Api.availableTickets(category.eventId(), category.categoryId())).isEqualTo(7);

        Api.Answer bigger = Api.editCategory(category.categoryId(), Map.of("total", 20));
        assertThat(bigger.status()).isEqualTo(200);
        assertThat(Api.availableTickets(category.eventId(), category.categoryId())).as("available after a bigger total")
                .isEqualTo(17);

        Api.Answer tooSmall = Api.editCategory(category.categoryId(), Map.of("total", 2));
        assertThat(tooSmall.status()).isEqualTo(409);
        assertThat(Api.JSON.readTree(tooSmall.body()).path("message").asString()).contains("3 tickets are held");
        assertThat(Api.availableTickets(category.eventId(), category.categoryId())).as("available after a refused total")
                .isEqualTo(17);

        assertThat(Api.editCategory(category.categoryId(), Map.of("total", 3)).status()).isEqualTo(200);
        assertThat(Api.availableTickets(category.eventId(), category.categoryId())).isZero();

        assertThat(Api.cancelOrder(held.orderId(), held.buyer()).status()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30))
                .until(() -> Api.availableTickets(category.eventId(), category.categoryId()) == 3);
        Consistency.assertSettledAndConsistent(category.categoryId(), 3, 1);
    }

    @Test
    void aPriceChangeAppliesOnlyToOrdersPlacedAfterIt() throws IOException {
        Api.Category category = Api.createCategory(10);
        Held before = holdTickets(category, 1);

        assertThat(Api.editCategory(category.categoryId(), Map.of("price", 200_000)).status()).isEqualTo(200);
        Held after = holdTickets(category, 1);

        assertThat(Api.getOrder(before.orderId(), before.buyer()).path("amount").asLong()).isEqualTo(150_000);
        assertThat(Api.getOrder(after.orderId(), after.buyer()).path("amount").asLong()).isEqualTo(200_000);
        assertThat(Api.cancelOrder(before.orderId(), before.buyer()).status()).isEqualTo(200);
        assertThat(Api.cancelOrder(after.orderId(), after.buyer()).status()).isEqualTo(200);
    }

    @Test
    void cancellingAHeldOrderReleasesItsTicketsAndShowsInMyOrders() throws IOException {
        int total = 10;
        Api.Category category = Api.createCategory(total);
        Held held = holdTickets(category, 3);
        assertThat(Api.availableTickets(category.eventId(), category.categoryId())).isEqualTo(total - 3);

        Api.Answer cancelled = Api.cancelOrder(held.orderId(), held.buyer());

        assertThat(cancelled.status()).isEqualTo(200);
        assertThat(Api.JSON.readTree(cancelled.body()).path("status").asString()).isEqualTo("CANCELLED");
        await().atMost(Duration.ofSeconds(30))
                .until(() -> Api.availableTickets(category.eventId(), category.categoryId()) == total);
        JsonNode mine = Api.listOrders(held.buyer());
        assertThat(mine.size()).isEqualTo(1);
        assertThat(mine.get(0).path("orderId").asString()).isEqualTo(held.orderId().toString());
        assertThat(mine.get(0).path("status").asString()).isEqualTo("CANCELLED");

        assertThat(Api.cancelOrder(held.orderId(), held.buyer()).status()).as("a second cancel").isEqualTo(409);
        assertThat(Api.cancelOrder(held.orderId(), "someone-else-" + UUID.randomUUID()).status())
                .as("another buyer's cancel").isEqualTo(404);
        assertThat(Api.getOrder(held.orderId(), held.buyer()).path("status").asString()).isEqualTo("CANCELLED");
        Consistency.assertSettledAndConsistent(category.categoryId(), total, 1);
        assertThat(Api.bankCharges()).doesNotContainKey(held.orderId().toString());
    }

    @Test
    void aPaidOrderCannotBeCancelled() throws IOException {
        Api.Category category = Api.createCategory(10);
        Held held = holdTickets(category, 2);
        Api.pay(held.orderId(), held.buyer(), "tok_ok");
        Api.awaitOrderStatus(held.orderId(), held.buyer(), "CONFIRMED", Duration.ofSeconds(30));

        assertThat(Api.cancelOrder(held.orderId(), held.buyer()).status()).isEqualTo(409);

        assertThat(Api.getOrder(held.orderId(), held.buyer()).path("status").asString()).isEqualTo("CONFIRMED");
        Consistency.assertSettledAndConsistent(category.categoryId(), 10, 1);
    }

    private record Held(UUID orderId, String buyer) {
    }

    private static Held holdTickets(Api.Category category, int quantity) {
        String buyer = "buyer-" + UUID.randomUUID();
        UUID orderId = Api.placeOrder(buyer, UUID.randomUUID().toString(), category.categoryId(), quantity);
        Api.awaitOrderStatus(orderId, buyer, "HELD", Duration.ofSeconds(30));
        return new Held(orderId, buyer);
    }
}
