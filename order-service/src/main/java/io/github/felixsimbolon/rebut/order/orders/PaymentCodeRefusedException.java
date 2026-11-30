package io.github.felixsimbolon.rebut.order.orders;

/** A payment code that exists but cannot start a payment now; answered 410 Gone with the message. */
class PaymentCodeRefusedException extends RuntimeException {

    PaymentCodeRefusedException(OrderStatus status) {
        super(PaymentCodes.refusal(status));
    }
}
