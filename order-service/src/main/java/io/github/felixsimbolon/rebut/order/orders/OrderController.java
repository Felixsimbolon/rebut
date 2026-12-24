package io.github.felixsimbolon.rebut.order.orders;

import io.github.felixsimbolon.rebut.order.OrderProperties;
import io.github.felixsimbolon.rebut.order.stock.StockGate;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class OrderController {

    /** Only a loose shape check: the mail server is the judge of whether an address exists. */
    static final String EMAIL_SHAPE = "[^@\\s]+@[^@\\s]+\\.[^@\\s]+";

    /**
     * {@code email} is optional. The confirmation mail goes there; without it the buyer only gets the log line.
     * The rest is for a reserved category: seatIds names the seats, and quantity may then be left out; bestAvailable
     * (the same as sending only a quantity) picks them, side by side unless together is false.
     */
    record PlaceOrder(@NotNull UUID categoryId, Integer quantity, @Size(max = 254) @Pattern(regexp = EMAIL_SHAPE) String email,
            List<@NotNull UUID> seatIds, Boolean bestAvailable, Boolean together) {

        /** Whether the request is about seats, so the category is a reserved one, or one that will refuse it. */
        boolean namesSeats() {
            return seatIds != null && !seatIds.isEmpty() || bestAvailable != null || together != null;
        }
    }

    record Accepted(UUID orderId, OrderStatus status) {
    }

    record OrderView(UUID orderId, OrderStatus status, UUID categoryId, int quantity,
            Instant holdExpiresAt, String failureReason, Long amount, String paymentCode, Instant paymentExpiresAt,
            List<String> seats) {
    }

    record Pay(@NotBlank String paymentMethod) {
    }

    record Message(String message) {
    }

    /** What "My orders" shows; older orders are still readable one by one. */
    static final int LIST_LIMIT = 50;

    private final Orders orders;
    private final OrderProperties properties;
    private final StockGate stockGate;

    OrderController(Orders orders, OrderProperties properties, StockGate stockGate) {
        this.orders = orders;
        this.properties = properties;
        this.stockGate = stockGate;
    }

    @PostMapping("/orders")
    ResponseEntity<Accepted> place(
            @RequestHeader("X-Buyer-Id") @NotBlank String buyerId,
            @RequestHeader("Idempotency-Key") @NotBlank String idempotencyKey,
            @Valid @RequestBody PlaceOrder request) {
        SeatRequest seats = new SeatRequest(request.seatIds(), request.together());
        int quantity = request.quantity() != null ? request.quantity() : seats.seatIds().size();
        if (quantity < 1 || quantity > properties.maxTicketsPerOrder()) {
            throw badRequest("Quantity must be between 1 and " + properties.maxTicketsPerOrder());
        }
        if (!seats.seatIds().isEmpty()) {
            if (seats.seatIds().size() != quantity) {
                throw badRequest("The quantity must be the number of seats named");
            }
            if (new HashSet<>(seats.seatIds()).size() != quantity) {
                throw badRequest("Each seat can be named once");
            }
            if (Boolean.TRUE.equals(request.bestAvailable())) {
                throw badRequest("Send either seatIds or bestAvailable, not both");
            }
        }
        // The stock counter is for general categories only; seat rows decide for a reserved one.
        StockGate.Outcome gate = request.namesSeats()
                ? StockGate.Outcome.SKIPPED
                : stockGate.admit(buyerId, idempotencyKey, request.categoryId(), quantity);
        if (gate == StockGate.Outcome.TURNED_AWAY) {
            throw soldOutAtTheDoor();
        }
        Orders.Placed placed;
        try {
            placed = orders.place(buyerId, idempotencyKey, request.categoryId(), quantity, gate.tookStock(),
                    request.email(), seats);
        } catch (IdempotencyKeyReusedException e) {
            giveBackOwnTake(gate, request.categoryId(), quantity);
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
        }
        if (!placed.created()) {
            giveBackOwnTake(gate, request.categoryId(), quantity);
        }
        Order order = placed.order();
        return ResponseEntity.accepted()
                .location(URI.create("/orders/" + order.id()))
                .body(new Accepted(order.id(), order.status()));
    }

    /** This call took tickets but the key already had its order, which owns the tickets of the first call. */
    private void giveBackOwnTake(StockGate.Outcome gate, UUID categoryId, int quantity) {
        if (gate == StockGate.Outcome.PASSED) {
            stockGate.giveBack(categoryId, quantity);
        }
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    /** The problem's own status is the HTTP number, so the order status the buyer would have seen is a separate property. */
    private static ErrorResponseException soldOutAtTheDoor() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "No tickets are left in this category; no order was created");
        problem.setTitle("Sold out");
        problem.setProperty("orderStatus", OrderStatus.SOLD_OUT.name());
        return new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }

    @GetMapping("/orders/{orderId}")
    OrderView get(@PathVariable UUID orderId, @RequestHeader("X-Buyer-Id") @NotBlank String buyerId) {
        Order order = orders.find(orderId, buyerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order " + orderId + " not found"));
        return view(order);
    }

    @GetMapping("/orders")
    List<OrderView> list(@RequestHeader("X-Buyer-Id") @NotBlank String buyerId) {
        return orders.recent(buyerId, LIST_LIMIT).stream().map(OrderController::view).toList();
    }

    /** Answers 404 for an order of another buyer exactly as for an unknown one, so ids are not probed. */
    @PostMapping("/orders/{orderId}/cancel")
    ResponseEntity<?> cancel(@PathVariable UUID orderId, @RequestHeader("X-Buyer-Id") @NotBlank String buyerId) {
        Order order;
        try {
            order = orders.cancel(orderId, buyerId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order " + orderId + " not found"));
        } catch (NotCancellableException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(new Message(e.getMessage()));
        }
        return ResponseEntity.ok(view(order));
    }

    private static OrderView view(Order order) {
        return new OrderView(order.id(), order.status(), order.categoryId(), order.quantity(),
                order.holdExpiresAt(), order.failureReason(), order.amount(), order.paymentCode(),
                order.paymentExpiresAt(), order.seats());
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
