package io.github.felixsimbolon.rebut.fakebank;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class RefundTests extends BankTestBase {

    @Test
    void chargedBecomesRefunded() {
        charge("order-1", 150000, "tok_ok");

        var result = refund("order-1");

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("REFUNDED");
        assertThat(result).bodyJson().extractingPath("$.amount").isEqualTo(150000);
        assertThat(get("order-1")).bodyJson().extractingPath("$.status").isEqualTo("REFUNDED");
    }

    @Test
    void refundingTwiceAnswers200Again() {
        charge("order-2", 150000, "tok_ok");
        refund("order-2");

        var again = refund("order-2");

        assertThat(again).hasStatus(HttpStatus.OK);
        assertThat(again).bodyJson().extractingPath("$.status").isEqualTo("REFUNDED");
    }

    @Test
    void declinedCannotBeRefunded() {
        charge("order-3", 150000, "tok_decline");

        assertThat(refund("order-3")).hasStatus(HttpStatus.CONFLICT);
        assertThat(get("order-3")).bodyJson().extractingPath("$.status").isEqualTo("DECLINED");
    }

    @Test
    void unknownKeyAnswers404() {
        assertThat(refund("never-seen")).hasStatus(HttpStatus.NOT_FOUND);
    }
}
