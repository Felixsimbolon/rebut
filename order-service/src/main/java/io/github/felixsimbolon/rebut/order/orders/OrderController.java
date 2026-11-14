package io.github.felixsimbolon.rebut.order.orders;

import io.github.felixsimbolon.rebut.order.OrderProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class OrderController {

    record PlaceOrder(@NotNull UUID categoryId, int quantity) {
    }

    record Accepted(UUID orderId, OrderStatus status) {
    }

    record OrderView(UUID orderId, OrderStatus status, UUID categoryId, int quantity,
            Instant holdExpiresAt, String failureReason, Long amount) {
    }

    record Pay(@NotBlank String paymentMethod) {
    }

    private final Orders orders;
    private final OrderProperties properties;

    OrderController(Orders orders, OrderProperties properties) {
        this.orders = orders;
        this.properties = properties;
    }

    @PostMapping("/orders")
    ResponseEntity<Accepted> place(
            @RequestHeader("X-Buyer-Id") @NotBlank String buyerId,
            @RequestHeader("Idempotency-Key") @NotBlank String idempotencyKey,
            @Valid @RequestBody PlaceOrder request) {
        if (request.quantity() < 1 || request.quantity() > properties.maxTicketsPerOrder()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Quantity must be between 1 and " + properties.maxTicketsPerOrder());
        }
        Order order;
        try {
            order = orders.place(buyerId, idempotencyKey, request.categoryId(), request.quantity());
        } catch (IdempotencyKeyReusedException e) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
        }
        return ResponseEntity.accepted()
                .location(URI.create("/orders/" + order.id()))
                .body(new Accepted(order.id(), order.status()));
    }

    @GetMapping("/orders/{orderId}")
    OrderView get(@PathVariable UUID orderId, @RequestHeader("X-Buyer-Id") @NotBlank String buyerId) {
        Order order = orders.find(orderId, buyerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order " + orderId + " not found"));
        return new OrderView(order.id(), order.status(), order.categoryId(), order.quantity(),
                order.holdExpiresAt(), order.failureReason(), order.amount());
    }

    @PostMapping("/orders/{orderId}/pay")
    ResponseEntity<Accepted> pay(@PathVariable UUID orderId, @RequestHeader("X-Buyer-Id") @NotBlank String buyerId,
            @Valid @RequestBody Pay request) {
        Order order;
        try {
            order = orders.pay(orderId, buyerId, request.paymentMethod())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order " + orderId + " not found"));
        } catch (NotPayableException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        }
        return ResponseEntity.accepted()
                .location(URI.create("/orders/" + order.id()))
                .body(new Accepted(order.id(), order.status()));
    }
}
