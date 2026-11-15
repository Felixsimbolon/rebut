package io.github.felixsimbolon.rebut.contracts;

public final class Topics {

    /** Order to Inventory: what to do with an order's tickets. */
    public static final String INVENTORY_COMMANDS = "inventory.commands";

    /** Inventory to Order: what happened to an order's tickets. */
    public static final String INVENTORY_EVENTS = "inventory.events";

    /** Order to Payment: charge or refund an order. */
    public static final String PAYMENT_COMMANDS = "payment.commands";

    /** Payment to Order: what happened to an order's payment. */
    public static final String PAYMENT_EVENTS = "payment.events";

    private Topics() {
    }
}
