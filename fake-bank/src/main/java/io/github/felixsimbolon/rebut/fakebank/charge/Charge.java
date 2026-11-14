package io.github.felixsimbolon.rebut.fakebank.charge;

public record Charge(String idempotencyKey, ChargeStatus status, long amount, String paymentMethod) {

    Charge withStatus(ChargeStatus newStatus) {
        return new Charge(idempotencyKey, newStatus, amount, paymentMethod);
    }
}
