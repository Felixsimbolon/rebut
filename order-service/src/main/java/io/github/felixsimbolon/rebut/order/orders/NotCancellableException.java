package io.github.felixsimbolon.rebut.order.orders;

class NotCancellableException extends RuntimeException {

    NotCancellableException(OrderStatus status) {
        super("An order in status " + status + " cannot be cancelled, only a held order can");
    }
}
