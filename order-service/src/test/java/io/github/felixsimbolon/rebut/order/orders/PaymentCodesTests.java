package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PaymentCodesTests {

    private final PaymentCodes codes = new PaymentCodes();

    @Test
    void everyCodeIsSixteenDigitsIncludingOnesThatStartWithZero() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 5_000; i++) {
            String code = codes.next();
            assertThat(code).matches("[0-9]{16}");
            seen.add(code);
        }
        assertThat(seen).hasSize(5_000);
    }

    @Test
    void onlyExactlySixteenDigitsAreWellFormed() {
        assertThat(PaymentCodes.wellFormed("0000000000000001")).isTrue();
        assertThat(PaymentCodes.wellFormed("000000000000001")).isFalse();
        assertThat(PaymentCodes.wellFormed("00000000000000001")).isFalse();
        assertThat(PaymentCodes.wellFormed("000000000000000a")).isFalse();
        assertThat(PaymentCodes.wellFormed(" 000000000000001")).isFalse();
        assertThat(PaymentCodes.wellFormed("0000000000000001\n")).isFalse();
        assertThat(PaymentCodes.wellFormed(null)).isFalse();
    }

    @Test
    void everyStatusHasAMessage() {
        for (OrderStatus status : OrderStatus.values()) {
            assertThat(PaymentCodes.refusal(status)).isNotBlank();
        }
        assertThat(PaymentCodes.refusal(OrderStatus.EXPIRED)).isEqualTo("This payment code has expired");
        assertThat(PaymentCodes.refusal(OrderStatus.CANCELLED)).isEqualTo("This order was cancelled");
        assertThat(PaymentCodes.refusal(OrderStatus.PAYING)).isEqualTo("This order is already paid");
        assertThat(PaymentCodes.refusal(OrderStatus.CONFIRMED)).isEqualTo("This order is already paid");
    }
}
