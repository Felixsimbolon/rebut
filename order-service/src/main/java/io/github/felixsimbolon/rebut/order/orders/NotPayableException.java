package io.github.felixsimbolon.rebut.order.orders;

class NotPayableException extends RuntimeException {

    private final OrderStatus status;

    NotPayableException(OrderStatus status) {
        super("An order in status " + status + " cannot be paid");
        this.status = status;
    }

    OrderStatus status() {
        return status;
    }
}
