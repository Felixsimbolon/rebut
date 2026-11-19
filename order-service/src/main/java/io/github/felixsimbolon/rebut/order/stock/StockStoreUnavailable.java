package io.github.felixsimbolon.rebut.order.stock;

/** Redis did not answer: refused, lost, or slower than the command timeout. */
final class StockStoreUnavailable extends RuntimeException {

    private final boolean timeout;

    StockStoreUnavailable(Throwable cause, boolean timeout) {
        super(cause);
        this.timeout = timeout;
    }

    boolean timeout() {
        return timeout;
    }
}
