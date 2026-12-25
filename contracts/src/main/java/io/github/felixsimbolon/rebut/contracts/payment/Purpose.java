package io.github.felixsimbolon.rebut.contracts.payment;

/**
 * What a payment is for, which decides the saga in Order its events belong to. A message from before resale has
 * no purpose and means ORDER. The message's orderId is the order's id, or for RESALE the resale purchase's id.
 */
public enum Purpose {
    ORDER,
    RESALE
}
