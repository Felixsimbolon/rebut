package io.github.felixsimbolon.rebut.e2e;

import java.time.Duration;
import java.util.Set;
import java.util.UUID;

/**
 * A buyer who has already joined: polls as the gateway says, orders with the token once admitted, pays with tok_ok
 * when the tickets are held, and follows the order to its end.
 */
final class RoomBuyer {

    /**
     * @param queueEnd       ADMITTED, or SOLD_OUT when the queue told the buyer nothing was left
     * @param orderStatus    final order status, null when the buyer never ordered
     * @param admittedAtNanos {@link System#nanoTime()} when the poll that showed the token returned, 0 if never admitted
     * @param soldOutAtNanos  the same for the poll that said SOLD_OUT, 0 if never told
     */
    record Result(String buyerId, String queueEnd, String token, UUID orderId, String orderStatus,
            long admittedAtNanos, long soldOutAtNanos) {
    }

    private static final Set<String> HELD_OR_SOLD_OUT = Set.of("HELD", "SOLD_OUT", "FAILED", "EXPIRED");
    private static final Duration ORDER_TIMEOUT = Duration.ofSeconds(90);

    private RoomBuyer() {
    }

    /** {@code firstWaitSeconds} is the pollAfterSeconds the join answer gave. */
    static Result run(Api.Category category, String buyerId, int quantity, long firstWaitSeconds) {
        long wait = Math.max(1, firstWaitSeconds);
        while (true) {
            sleep(Duration.ofSeconds(wait));
            Api.QueueView view = Api.queueStatus(category.eventId(), buyerId);
            if (view.unavailable()) {
                wait = view.waitSeconds();
                continue;
            }
            switch (view.status()) {
                case "WAITING" -> wait = view.waitSeconds();
                case "SOLD_OUT" -> {
                    return new Result(buyerId, "SOLD_OUT", null, null, null, 0, System.nanoTime());
                }
                case "ADMITTED" -> {
                    return order(category, buyerId, quantity, view.token(), System.nanoTime());
                }
                default -> throw new AssertionError("Buyer " + buyerId + " was told " + view.status() + " while queued");
            }
        }
    }

    /** What a buyer does once it holds a token: order, pay if held, wait for the end. */
    static Result order(Api.Category category, String buyerId, int quantity, String token, long admittedAtNanos) {
        UUID orderId = Api.placeOrder(buyerId, "key-" + buyerId, category.categoryId(), quantity, token);
        String status = awaitAnyStatus(orderId, buyerId, HELD_OR_SOLD_OUT);
        if (status.equals("HELD")) {
            Api.pay(orderId, buyerId, "tok_ok");
            Api.awaitOrderStatus(orderId, buyerId, "CONFIRMED", ORDER_TIMEOUT);
            status = "CONFIRMED";
        }
        return new Result(buyerId, "ADMITTED", token, orderId, status, admittedAtNanos, 0);
    }

    private static String awaitAnyStatus(UUID orderId, String buyerId, Set<String> statuses) {
        long giveUp = System.nanoTime() + ORDER_TIMEOUT.toNanos();
        while (true) {
            String status = Api.getOrder(orderId, buyerId).path("status").asString();
            if (statuses.contains(status)) {
                return status;
            }
            if (System.nanoTime() > giveUp) {
                throw new AssertionError("Order " + orderId + " of " + buyerId + " was still " + status + " after " + ORDER_TIMEOUT);
            }
            sleep(Duration.ofMillis(500));
        }
    }

    private static void sleep(Duration pause) {
        try {
            Thread.sleep(pause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting in the queue", e);
        }
    }
}
