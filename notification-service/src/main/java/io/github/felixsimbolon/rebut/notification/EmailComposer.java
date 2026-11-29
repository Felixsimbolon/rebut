package io.github.felixsimbolon.rebut.notification;

import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob.Kind;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** Turns a job into the mail text: what was ordered, the final status, and what that status means. Plain text. */
@Component
class EmailComposer {

    /** A mail ready to send. */
    record Email(String to, String subject, String body) {
    }

    private final CategoryNames categories;

    EmailComposer(CategoryNames categories) {
        this.categories = categories;
    }

    /** The job must carry an address. Looks the category's name up, which can take as long as the lookup timeout. */
    Email compose(NotificationJob job) {
        String name = categories.nameOf(job.categoryId()).map(EmailComposer::oneLine).orElse(null);
        return new Email(job.email(), subject(job.kind(), job.quantity(), name), body(job, name));
    }

    private static String subject(Kind kind, Integer quantity, String name) {
        return switch (kind) {
            case CONFIRMED -> "Order confirmed" + what(quantity, name);
            case PAYMENT_FAILED -> "Payment did not go through" + what(quantity, name);
            case EXPIRED -> "Your ticket hold ran out" + what(quantity, name);
            case REFUNDED -> "Your payment was refunded" + what(quantity, name);
        };
    }

    private static String what(Integer quantity, String name) {
        if (quantity == null || name == null) {
            return "";
        }
        return ": " + plural(quantity) + ", " + name;
    }

    private static String body(NotificationJob job, String name) {
        List<String> lines = new ArrayList<>();
        lines.add(status(job.kind()));
        lines.add("");
        lines.add("Order: " + job.orderId());
        if (name != null) {
            lines.add("Category: " + name);
        } else if (job.categoryId() != null) {
            lines.add("Category id: " + job.categoryId());
        }
        if (job.quantity() != null) {
            lines.add("Tickets: " + job.quantity());
        }
        lines.add("Status: " + job.kind());
        lines.add("");
        lines.add(explanation(job.kind()));
        lines.add("");
        lines.add("This is a demo. The bank is a fake one and no real money moved. This message went to a Mailpit inbox "
                + "on the machine that runs the demo and was not delivered anywhere else.");
        return String.join("\n", lines) + "\n";
    }

    private static String status(Kind kind) {
        return switch (kind) {
            case CONFIRMED -> "Your order is confirmed.";
            case PAYMENT_FAILED -> "Your payment did not go through.";
            case EXPIRED -> "The hold on your tickets ran out.";
            case REFUNDED -> "Your payment was refunded.";
        };
    }

    private static String explanation(Kind kind) {
        return switch (kind) {
            case CONFIRMED -> "The payment went through and the tickets are yours.";
            case PAYMENT_FAILED -> "The bank did not complete the payment, so this order is closed and its tickets went back on sale.";
            case EXPIRED -> "The tickets were held for you, and the hold ran out before a payment finished, so they went back on sale. "
                    + "If a payment still goes through after this, you get one more email when it is refunded.";
            case REFUNDED -> "The payment arrived after the hold had run out and the tickets could not be confirmed for you, "
                    + "so the payment was refunded.";
        };
    }

    private static String plural(int quantity) {
        return quantity + (quantity == 1 ? " ticket" : " tickets");
    }

    /** A name goes into the subject line, so a line break in it would start a new header. */
    private static String oneLine(String text) {
        return text.replaceAll("[\\p{Cntrl}]+", " ").strip();
    }
}
