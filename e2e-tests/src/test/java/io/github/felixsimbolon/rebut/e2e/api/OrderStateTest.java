package io.github.felixsimbolon.rebut.e2e.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;

import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Moves an order may not make. The order service guards each status change, so the refusal is a 409, or a 410 by code. */
@Tag("system")
class OrderStateTest {

    @Test
    void aConfirmedOrderCannotBeCancelled() {
        Rest.Held held = Rest.heldOrder(1);
        Rest.pay(held.buyer(), held.orderId(), "tok_ok").then().statusCode(202);
        Rest.awaitStatus(held.buyer(), held.orderId(), "CONFIRMED");

        Rest.cancel(held.buyer(), held.orderId()).then().statusCode(409).body("message", containsString("CONFIRMED"));

        Rest.order(held.buyer(), held.orderId()).then().body("status", equalTo("CONFIRMED"));
    }

    @Test
    void aCancelledOrderCannotBePaid() {
        Rest.Held held = Rest.heldOrder(1);
        Rest.cancel(held.buyer(), held.orderId()).then().statusCode(200);

        Rest.pay(held.buyer(), held.orderId(), "tok_ok").then().statusCode(409).body("detail", containsString("CANCELLED"));

        Rest.order(held.buyer(), held.orderId()).then().body("status", equalTo("CANCELLED"));
    }

    @Test
    void aCancelledOrderCannotBePaidByItsCodeEither() {
        Rest.Held held = Rest.heldOrder(1);
        Rest.cancel(held.buyer(), held.orderId()).then().statusCode(200);

        Rest.payByCode(held.paymentCode(), Rest.newKey(), "tok_ok").then().statusCode(410)
                .body("message", containsString("cancelled"));
        Rest.gatewayAs("stranger-" + Rest.newBuyer()).get("/payments/{code}", held.paymentCode())
                .then().statusCode(200).body("payable", equalTo(false));
    }

    @Test
    void aCancelledOrderCannotBeCancelledAgain() {
        Rest.Held held = Rest.heldOrder(1);
        Rest.cancel(held.buyer(), held.orderId()).then().statusCode(200);

        Rest.cancel(held.buyer(), held.orderId()).then().statusCode(409).body("message", containsString("CANCELLED"));
    }

    @Test
    void payingTwiceIsIdempotentAndTheBankChargesOnce() {
        Rest.Held held = Rest.heldOrder(2);

        Rest.pay(held.buyer(), held.orderId(), "tok_ok").then().statusCode(202);
        Rest.pay(held.buyer(), held.orderId(), "tok_ok").then().statusCode(202);
        Rest.awaitStatus(held.buyer(), held.orderId(), "CONFIRMED");
        Rest.pay(held.buyer(), held.orderId(), "tok_ok").then().statusCode(202).body("orderId", equalTo(held.orderId().toString()));

        Rest.inventory().get("/admin/events/{id}/summary", held.category().eventId()).then()
                .body("[0].sold", equalTo(2)).body("[0].held", equalTo(0));
        Rest.order(held.buyer(), held.orderId()).then().body("status", equalTo("CONFIRMED"));
    }

    @Test
    void aSecondPayWithAnotherCardDoesNotStartASecondPayment() {
        Rest.Held held = Rest.heldOrder(1);
        Rest.pay(held.buyer(), held.orderId(), "tok_ok").then().statusCode(202);

        Rest.pay(held.buyer(), held.orderId(), "tok_decline").then().statusCode(202);

        Rest.awaitStatus(held.buyer(), held.orderId(), "CONFIRMED");
    }

    @Test
    void aConfirmedOrderCannotBePaidByItsCodeWithAnotherKey() {
        Rest.Held held = Rest.heldOrder(1);
        Rest.pay(held.buyer(), held.orderId(), "tok_ok").then().statusCode(202);
        Rest.awaitStatus(held.buyer(), held.orderId(), "CONFIRMED");

        Rest.payByCode(held.paymentCode(), Rest.newKey(), "tok_ok").then().statusCode(410)
                .body("message", containsString("already paid"));
    }

    @Test
    void anOrderWhosePaymentFailedCannotBeCancelled() {
        Rest.Held held = Rest.heldOrder(1);
        Rest.pay(held.buyer(), held.orderId(), "tok_decline").then().statusCode(202);
        Rest.awaitStatus(held.buyer(), held.orderId(), "PAYMENT_FAILED");

        Rest.cancel(held.buyer(), held.orderId()).then().statusCode(409).body("message", containsString("PAYMENT_FAILED"));
        Rest.payByCode(held.paymentCode(), Rest.newKey(), "tok_ok").then().statusCode(410)
                .body("message", containsString("failed"));
    }

    @Test
    void anOrderThatExpiredCannotBePaidOrCancelled() {
        Rest.Held held = Rest.heldOrder(1);
        // The e2e override holds for 30 seconds and the sweeper runs every second, so allow the hold plus a margin.
        Rest.awaitStatus(held.buyer(), held.orderId(), "EXPIRED", Duration.ofSeconds(120));

        Rest.pay(held.buyer(), held.orderId(), "tok_ok").then().statusCode(409).body("detail", containsString("EXPIRED"));
        Rest.cancel(held.buyer(), held.orderId()).then().statusCode(409).body("message", containsString("EXPIRED"));
        Rest.payByCode(held.paymentCode(), Rest.newKey(), "tok_ok").then().statusCode(410)
                .body("message", containsString("expired"));
        Rest.gatewayAs("stranger-" + Rest.newBuyer()).get("/payments/{code}", held.paymentCode())
                .then().statusCode(200).body("payable", equalTo(false));

        Rest.order(held.buyer(), held.orderId()).then().body("status", equalTo("EXPIRED"));
        assertThat((Integer) Rest.inventory().get("/admin/categories/{id}/available", held.category().categoryId())
                .then().extract().path("available")).isEqualTo(50);
    }

    @Test
    void aFailedOrderForAnUnknownCategoryCannotBePaidOrCancelled() {
        String buyer = Rest.newBuyer();
        java.util.UUID orderId = Rest.acceptedOrder(buyer, java.util.UUID.randomUUID(), 1);
        Rest.awaitStatus(buyer, orderId, "FAILED");

        Rest.pay(buyer, orderId, "tok_ok").then().statusCode(409);
        Rest.cancel(buyer, orderId).then().statusCode(409);
    }
}
