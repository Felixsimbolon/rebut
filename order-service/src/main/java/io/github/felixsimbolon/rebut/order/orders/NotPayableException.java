package io.github.felixsimbolon.rebut.order.orders;

class NotPayableException extends RuntimeException {

    NotPayableException(OrderStatus status) {
        super("An order in status " + status + " cannot be paid");
    }
}
