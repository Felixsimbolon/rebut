package io.github.felixsimbolon.rebut.order.orders;

import java.security.SecureRandom;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Makes payment codes and decides what a code that cannot be paid is told. */
@Component
class PaymentCodes {

    static final int LENGTH = 16;

    private static final Pattern SHAPE = Pattern.compile("[0-9]{" + LENGTH + "}");
    private static final long BOUND = 10_000_000_000_000_000L;

    private final SecureRandom random = new SecureRandom();

    /** Guessing a code must not be easier than guessing 16 digits, so this is not a Random and not a counter. */
    String next() {
        return String.format("%0" + LENGTH + "d", random.nextLong(BOUND));
    }

    static boolean wellFormed(String code) {
        return code != null && SHAPE.matcher(code).matches();
    }

    /** What the buyer is told when the code cannot start a payment; the status is the one the order has now. */
    static String refusal(OrderStatus status) {
        return switch (status) {
            case HELD, EXPIRED -> "This payment code has expired";
            case CANCELLED -> "This order was cancelled";
            case PAYING, PAYMENT_CHECKING, CONFIRMING, CONFIRMED -> "This order is already paid";
            case REFUND_PENDING, REFUNDED -> "This order was paid and then refunded";
            case PAYMENT_FAILED -> "The payment for this order failed and the tickets were released";
            case PENDING, SOLD_OUT, FAILED -> "This order cannot be paid";
        };
    }
}
