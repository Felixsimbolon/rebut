package io.github.felixsimbolon.rebut.fakebank.charge;

import java.util.Arrays;
import java.util.Optional;

/** Test tokens, like the test cards of a real provider: the token picks the outcome. */
enum PaymentMethod {
    OK("tok_ok", ChargeStatus.CHARGED),
    DECLINE("tok_decline", ChargeStatus.DECLINED),
    SLOW("tok_slow", ChargeStatus.PROCESSING),
    NO_REPLY("tok_no_reply", ChargeStatus.CHARGED);

    private final String token;
    private final ChargeStatus initialStatus;

    PaymentMethod(String token, ChargeStatus initialStatus) {
        this.token = token;
        this.initialStatus = initialStatus;
    }

    ChargeStatus initialStatus() {
        return initialStatus;
    }

    static Optional<PaymentMethod> fromToken(String token) {
        return Arrays.stream(values()).filter(method -> method.token.equals(token)).findFirst();
    }
}
