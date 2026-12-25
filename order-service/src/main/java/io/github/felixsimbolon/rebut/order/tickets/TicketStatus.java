package io.github.felixsimbolon.rebut.order.tickets;

public enum TicketStatus {
    ACTIVE,
    /** A claim code is out; the owner can still cancel it. */
    TRANSFER_PENDING,
    LISTED
}
