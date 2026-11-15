package io.github.felixsimbolon.rebut.fakebank.charge;

record ChargeResponse(String idempotencyKey, ChargeStatus status, long amount) {

    static ChargeResponse from(Charge charge) {
        return new ChargeResponse(charge.idempotencyKey(), charge.status(), charge.amount());
    }
}
