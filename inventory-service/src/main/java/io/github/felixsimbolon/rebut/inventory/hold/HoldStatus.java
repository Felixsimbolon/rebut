package io.github.felixsimbolon.rebut.inventory.hold;

public enum HoldStatus {
    HELD,
    CONFIRMED,
    /** Given back on request, for example after the bank declined the payment. */
    RELEASED,
    /** Given back by the sweeper because nobody paid before the deadline. */
    EXPIRED,
    /** Not enough tickets were left. Stored so a repeated request gets the same answer. */
    REJECTED
}
