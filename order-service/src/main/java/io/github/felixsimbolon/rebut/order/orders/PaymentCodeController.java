package io.github.felixsimbolon.rebut.order.orders;

import io.github.felixsimbolon.rebut.order.orders.OrderController.Accepted;
import io.github.felixsimbolon.rebut.order.orders.OrderController.Message;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Pays an order by its code, like a bank virtual account: whoever holds the code may look at it and pay it,
 * so the buyer id is neither asked for nor ever returned.
 */
@RestController
class PaymentCodeController {

    /** What the payer needs to see before paying; no buyer id. */
    record PaymentView(String paymentCode, UUID orderId, OrderStatus status, Long amount, Instant paymentExpiresAt,
            UUID categoryId, int quantity, boolean payable) {
    }

    record Card(@NotBlank String card) {
    }

    private final Orders orders;

    PaymentCodeController(Orders orders) {
        this.orders = orders;
    }

    /** An unknown and a malformed code are both 404, so the answer says nothing about which codes exist. */
    @GetMapping("/payments/{code}")
    PaymentView get(@PathVariable String code) {
        Order order = orders.findByCode(code)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment code not found"));
        return new PaymentView(order.paymentCode(), order.id(), order.status(), order.amount(),
                order.paymentExpiresAt(), order.categoryId(), order.quantity(), orders.payableByCode(order));
    }

    @PostMapping("/payments/{code}/pay")
    ResponseEntity<Accepted> pay(@PathVariable String code, @RequestHeader("Idempotency-Key") @NotBlank String key,
            @Valid @RequestBody Card request) {
        Order order = orders.payByCode(code, key, request.card())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment code not found"));
        return ResponseEntity.accepted()
                .location(URI.create("/orders/" + order.id()))
                .body(new Accepted(order.id(), order.status()));
    }

    @ExceptionHandler(PaymentCodeRefusedException.class)
    ResponseEntity<Message> refused(PaymentCodeRefusedException e) {
        return ResponseEntity.status(HttpStatus.GONE).body(new Message(e.getMessage()));
    }
}
