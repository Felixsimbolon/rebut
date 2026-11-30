package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Paying with the 16-digit code instead of the order id, by someone who is not the buyer. */
class PaymentCodeTest extends E2eTest {

    @BeforeAll
    static void paymentAndBankAreUp() {
        Stack.awaitHealthy(Stack.PAYMENT);
        Stack.awaitHealthy(Stack.BANK);
    }

    @Test
    void anotherPersonPaysTheCodeAndTheOrderIsConfirmed() throws IOException {
        Api.Category category = Api.createCategory(10);
        String buyer = "buyer-" + UUID.randomUUID();
        UUID orderId = Api.placeOrder(buyer, UUID.randomUUID().toString(), category.categoryId(), 2);
        Api.awaitOrderStatus(orderId, buyer, "HELD", Duration.ofSeconds(30));
        String code = Api.getOrder(orderId, buyer).path("paymentCode").asString();
        assertThat(code).matches("[0-9]{16}");

        Api.Answer view = Api.lookupPaymentCode(code, "someone-else-" + UUID.randomUUID());
        assertThat(view.status()).isEqualTo(200);
        JsonNode shown = Api.JSON.readTree(view.body());
        assertThat(shown.path("payable").asBoolean()).isTrue();
        assertThat(shown.path("amount").asLong()).isEqualTo(300_000);
        assertThat(view.body()).doesNotContain(buyer);

        String key = UUID.randomUUID().toString();
        Api.Answer paid = Api.payByCodeOnce(code, "someone-else-" + UUID.randomUUID(), key, "tok_ok");
        assertThat(paid.status()).isEqualTo(202);
        Api.Answer again = Api.payByCodeOnce(code, "someone-else-" + UUID.randomUUID(), key, "tok_ok");
        assertThat(again.status()).isEqualTo(202);

        Api.awaitOrderStatus(orderId, buyer, "CONFIRMED", Duration.ofSeconds(30));
        Api.Answer afterwards = Api.payByCodeOnce(code, "someone-else-" + UUID.randomUUID(),
                UUID.randomUUID().toString(), "tok_ok");
        assertThat(afterwards.status()).isEqualTo(410);
        assertThat(afterwards.body()).contains("already paid");
        Consistency.assertSettledAndConsistent(category.categoryId(), 10, 1);
        summary("pay by code", "order CONFIRMED by a stranger holding the code, repeat key answered, bank charged once");
    }

    @Test
    void aCodeThatExpiredIsRefusedAndNothingIsCharged() throws IOException {
        Api.Category category = Api.createCategory(10);
        String buyer = "buyer-" + UUID.randomUUID();
        UUID orderId = Api.placeOrder(buyer, UUID.randomUUID().toString(), category.categoryId(), 1);
        Api.awaitOrderStatus(orderId, buyer, "HELD", Duration.ofSeconds(30));
        JsonNode order = Api.getOrder(orderId, buyer);
        String code = order.path("paymentCode").asString();
        Instant deadline = Instant.parse(order.path("paymentExpiresAt").asString());
        assertThat(deadline).isEqualTo(Instant.parse(order.path("holdExpiresAt").asString()));

        Api.awaitOrderStatus(orderId, buyer, "EXPIRED", Duration.ofSeconds(90));

        Api.Answer view = Api.lookupPaymentCode(code, "someone-else");
        assertThat(view.status()).isEqualTo(200);
        assertThat(Api.JSON.readTree(view.body()).path("payable").asBoolean()).isFalse();
        Api.Answer refused = Api.payByCodeOnce(code, "someone-else", UUID.randomUUID().toString(), "tok_ok");
        assertThat(refused.status()).isEqualTo(410);
        assertThat(refused.body()).contains("This payment code has expired");
        assertThat(Api.bankCharges()).doesNotContainKey(orderId.toString());
        assertThat(Api.lookupPaymentCode("0000000000000000", "someone-else").status()).isEqualTo(404);
        Consistency.assertSettledAndConsistent(category.categoryId(), 10, 1);
        summary("expired code", "pay by code after the deadline answered 410, no bank call, tickets back");
    }
}
