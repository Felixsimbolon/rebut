package io.github.felixsimbolon.rebut.demo.promise;

import io.github.felixsimbolon.rebut.demo.Backend.CategoryView;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * The three promises, checked on what the page can see from outside. One instance per rush: a breach is remembered,
 * because a count that was wrong for one read was wrong, and a pass for the hold promise is kept once it happened.
 * The rules follow e2e-tests' Consistency, which reads the databases; this reads Inventory's summary, the driver's
 * orders and the bank's charges.
 */
public final class Promises {

    public enum Status {
        pending, pass, fail
    }

    /** {@code rule} is the exact rule checked, shown next to the state. */
    public record Promise(int number, String title, String rule, Status status, String detail) {
    }

    /** One order as the driver last saw it. {@code finalAtNanos} is 0 while the order is in flight. */
    public record OrderView(String id, String status, int quantity, long finalAtNanos) {
    }

    /** The bank's charges by order id, and {@link System#nanoTime()} from just before they were read. */
    public record Charges(Map<String, String> byOrder, long readAtNanos) {
    }

    /** Everything one check needs; null summary or charges means that source did not answer. */
    public record Input(List<CategoryView> summary, int tickets, long confirmedTickets, Instant now, Instant endedAt,
            Duration holdLimit, Duration holdDuration, Duration holdMargin, List<OrderView> orders, Charges charges) {
    }

    private String ticketsBreach;
    private int ticketsReads;
    private boolean holdsReturned;
    private String holdsBreach;
    private String moneyBreach;

    public synchronized List<Promise> check(Input in) {
        return List.of(tickets(in), holds(in), money(in));
    }

    private Promise tickets(Input in) {
        String rule = "For every stand, sold + held is at most its total and available + held + sold equals its total."
                + " The tickets this page saw confirmed never exceed the tickets created.";
        if (in.summary() != null && ticketsBreach == null) {
            ticketsReads++;
            long held = 0;
            long sold = 0;
            for (CategoryView stand : in.summary()) {
                held += stand.held();
                sold += stand.sold();
                if (stand.sold() + stand.held() > stand.total()
                        || stand.available() + stand.held() + stand.sold() != stand.total()) {
                    ticketsBreach = stand.name() + ": available " + stand.available() + " + held " + stand.held()
                            + " + sold " + stand.sold() + " against a total of " + stand.total() + ".";
                }
            }
            if (ticketsBreach == null && in.confirmedTickets() > in.tickets()) {
                ticketsBreach = in.confirmedTickets() + " tickets were confirmed to buyers, but only " + in.tickets() + " exist.";
            }
            if (ticketsBreach == null) {
                return new Promise(1, "Never oversell", rule, Status.pass,
                        "Now: " + sold + " sold and " + held + " held of " + in.tickets() + ". Read " + ticketsReads + " times, no breach.");
            }
        }
        if (ticketsBreach != null) {
            return new Promise(1, "Never oversell", rule, Status.fail, ticketsBreach);
        }
        return new Promise(1, "Never oversell", rule, Status.pending,
                in.summary() == null ? "Inventory is not answering, or no rush has started." : "Waiting for the first read.");
    }

    private Promise holds(Input in) {
        String rule = "After the rush ends, held tickets reach 0 within the hold time (" + format(in.holdDuration())
                + ") plus a margin (" + format(in.holdMargin()) + ").";
        String title = "Unpaid holds come back";
        if (holdsBreach != null) {
            return new Promise(2, title, rule, Status.fail, holdsBreach);
        }
        if (holdsReturned) {
            return new Promise(2, title, rule, Status.pass, "No ticket is held any more.");
        }
        if (in.endedAt() == null) {
            return new Promise(2, title, rule, Status.pending, "Checked once the rush has ended.");
        }
        if (in.summary() == null) {
            return new Promise(2, title, rule, Status.pending, "Inventory is not answering.");
        }
        long held = in.summary().stream().mapToLong(CategoryView::held).sum();
        if (held == 0) {
            holdsReturned = true;
            return new Promise(2, title, rule, Status.pass, "No ticket is held any more.");
        }
        Duration waited = Duration.between(in.endedAt(), in.now());
        if (waited.compareTo(in.holdLimit()) > 0) {
            holdsBreach = held + " tickets are still held " + format(waited) + " after the rush ended.";
            return new Promise(2, title, rule, Status.fail, holdsBreach);
        }
        return new Promise(2, title, rule, Status.pending, held + " tickets held, " + format(waited) + " since the rush ended.");
    }

    private Promise money(Input in) {
        String rule = "Every bank charge for this rush's orders matches its order. CONFIRMED has a charge, REFUNDED has a"
                + " refunded charge, any other settled order has no charge or a declined one. A charge on an EXPIRED"
                + " order counts only once the order is REFUNDED.";
        String title = "Never charged without tickets or a refund";
        if (moneyBreach == null && in.charges() != null) {
            moneyBreach = firstMismatch(in);
        }
        if (moneyBreach != null) {
            return new Promise(3, title, rule, Status.fail, moneyBreach);
        }
        if (in.charges() == null) {
            return new Promise(3, title, rule, Status.pending, "The bank is not answering, or no rush has started.");
        }
        long matched = 0;
        for (OrderView order : in.orders()) {
            if (matches(order, in.charges()) == Match.YES) {
                matched++;
            }
        }
        int total = in.orders().size();
        boolean done = in.endedAt() != null && total > 0 && matched == total;
        return new Promise(3, title, rule, done ? Status.pass : Status.pending,
                matched + " of " + total + " orders settled and matching the bank" + (done ? "." : "; the rest are still in flight."));
    }

    private enum Match {
        YES, NOT_YET, NO
    }

    private static String firstMismatch(Input in) {
        for (OrderView order : in.orders()) {
            if (matches(order, in.charges()) == Match.NO) {
                String charge = in.charges().byOrder().get(order.id());
                return "Order " + order.id().substring(0, 8) + " is " + order.status() + " but the bank shows "
                        + (charge == null ? "no charge" : "a " + charge + " charge") + ".";
            }
        }
        return null;
    }

    /**
     * An order is judged only when it settled before the charges were read, since a charge is made before its order
     * is confirmed and a read that started earlier could miss it.
     */
    private static Match matches(OrderView order, Charges charges) {
        if (order.finalAtNanos() == 0 || order.finalAtNanos() > charges.readAtNanos()) {
            return Match.NOT_YET;
        }
        String charge = charges.byOrder().get(order.id());
        return switch (order.status()) {
            case "CONFIRMED" -> "CHARGED".equals(charge) ? Match.YES : Match.NO;
            case "REFUNDED" -> "REFUNDED".equals(charge) ? Match.YES : Match.NO;
            // A late payment goes EXPIRED, then REFUND_PENDING, then REFUNDED, so a charge here is the order still moving.
            case "EXPIRED" -> noChargeOrDeclined(charge) ? Match.YES : Match.NOT_YET;
            default -> noChargeOrDeclined(charge) ? Match.YES : Match.NO;
        };
    }

    private static boolean noChargeOrDeclined(String charge) {
        return charge == null || "DECLINED".equals(charge);
    }

    static String format(Duration duration) {
        long seconds = duration.toSeconds();
        return seconds >= 120 && seconds % 60 == 0 ? seconds / 60 + " min" : seconds + " s";
    }
}
