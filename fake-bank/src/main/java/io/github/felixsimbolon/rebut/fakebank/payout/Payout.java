package io.github.felixsimbolon.rebut.fakebank.payout;

/** Money the bank sent out. A payout either happened or was never received; there is no pending state. */
public record Payout(String idempotencyKey, long amount, String payee) {
}
