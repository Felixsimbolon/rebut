package io.github.felixsimbolon.rebut.order.orders;

/** The buyer sent a known Idempotency-Key with a different request. */
public class IdempotencyKeyReusedException extends RuntimeException {

    public IdempotencyKeyReusedException(String idempotencyKey) {
        super("Idempotency-Key '" + idempotencyKey + "' was already used for a different order");
    }
}
