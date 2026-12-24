package io.github.felixsimbolon.rebut.gateway.stream;

import java.util.Map;
import java.util.Set;

/**
 * What one order stream has told its client, so a status goes out only when it is news. A status read from Order is
 * the truth. A pushed one can be late, so it counts only if it is further along than what was sent: an order never
 * moves backwards.
 */
final class OrderProgress {

    /** How far along the purchase each status of the order service is; an order only moves to a higher number. */
    private static final Map<String, Integer> STAGE = Map.ofEntries(
            Map.entry("PENDING", 0),
            Map.entry("HELD", 1),
            Map.entry("PAYING", 2),
            Map.entry("PAYMENT_CHECKING", 3),
            Map.entry("CONFIRMING", 4),
            Map.entry("EXPIRED", 5),
            Map.entry("REFUND_PENDING", 6),
            Map.entry("CONFIRMED", 7),
            Map.entry("SOLD_OUT", 7),
            Map.entry("FAILED", 7),
            Map.entry("PAYMENT_FAILED", 7),
            Map.entry("CANCELLED", 7),
            Map.entry("REFUNDED", 7));

    /**
     * The stream ends after sending one of these. An EXPIRED order that was charged still moves on to a refund; a
     * client that waits for it reads the order.
     */
    private static final Set<String> TERMINAL =
            Set.of("CONFIRMED", "SOLD_OUT", "FAILED", "PAYMENT_FAILED", "CANCELLED", "REFUNDED", "EXPIRED");

    private String sent;

    /** False for a status this gateway has no place for, which then has to be read from Order. */
    static boolean known(String status) {
        return STAGE.containsKey(status);
    }

    boolean pushedIsNews(String status) {
        return sent == null || STAGE.get(status) > STAGE.getOrDefault(sent, -1);
    }

    boolean readIsNews(String status) {
        return !status.equals(sent);
    }

    void sent(String status) {
        sent = status;
    }

    boolean finished() {
        return sent != null && TERMINAL.contains(sent);
    }
}
