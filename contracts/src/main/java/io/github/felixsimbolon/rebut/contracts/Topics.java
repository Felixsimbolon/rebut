package io.github.felixsimbolon.rebut.contracts;

public final class Topics {

    /** Order to Inventory: what to do with an order's tickets. */
    public static final String INVENTORY_COMMANDS = "inventory.commands";

    /** Inventory to Order: what happened to an order's tickets. */
    public static final String INVENTORY_EVENTS = "inventory.events";

    private Topics() {
    }
}
