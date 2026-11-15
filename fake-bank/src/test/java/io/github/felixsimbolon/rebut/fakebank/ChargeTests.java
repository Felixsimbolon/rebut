package io.github.felixsimbolon.rebut.fakebank;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.fakebank.charge.ChargeStatus;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

class ChargeTests extends BankTestBase {

    @Test
    void okTokenIsChargedAndAnswers201() {
        var result = charge("order-1", 150000, "tok_ok");

        assertThat(result).hasStatus(HttpStatus.CREATED);
        assertThat(result).bodyJson().extractingPath("$.idempotencyKey").isEqualTo("order-1");
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("CHARGED");
        assertThat(result).bodyJson().extractingPath("$.amount").isEqualTo(150000);
        assertThat(store.all()).singleElement().satisfies(c -> assertThat(c.status()).isEqualTo(ChargeStatus.CHARGED));
    }

    @Test
    void declineTokenIsDeclinedAndAnswers402() {
        var result = charge("order-2", 90000, "tok_decline");

        assertThat(result).hasStatus(HttpStatus.PAYMENT_REQUIRED);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("DECLINED");
        assertThat(result).bodyJson().extractingPath("$.amount").isEqualTo(90000);
        assertThat(store.all()).singleElement().satisfies(c -> assertThat(c.status()).isEqualTo(ChargeStatus.DECLINED));
    }

    @Test
    void unknownTokenAnswers400AndRecordsNothing() {
        assertThat(charge("order-3", 100, "tok_whatever")).hasStatus(HttpStatus.BAD_REQUEST);

        assertThat(store.all()).isEmpty();
        assertThat(get("order-3")).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void invalidBodyAnswers400AndRecordsNothing() {
        assertThat(charge("", 100, "tok_ok")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(charge("order-4", 0, "tok_ok")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(charge("order-4", -5, "tok_ok")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(mvc.post().uri("/charges").contentType(MediaType.APPLICATION_JSON)
                .content("{\"idempotencyKey\": \"order-4\", \"amount\": 100}").exchange())
                .hasStatus(HttpStatus.BAD_REQUEST);

        assertThat(store.all()).isEmpty();
    }

    @Test
    void sameKeyAndAmountReturnsTheStoredStateWithoutChargingAgain() {
        charge("order-5", 150000, "tok_ok");

        var again = charge("order-5", 150000, "tok_ok");

        assertThat(again).hasStatus(HttpStatus.OK);
        assertThat(again).bodyJson().extractingPath("$.status").isEqualTo("CHARGED");
        assertThat(store.all()).hasSize(1);
    }

    @Test
    void repeatOfADeclinedChargeAnswers402Again() {
        charge("order-6", 150000, "tok_decline");

        var again = charge("order-6", 150000, "tok_decline");

        assertThat(again).hasStatus(HttpStatus.PAYMENT_REQUIRED);
        assertThat(again).bodyJson().extractingPath("$.status").isEqualTo("DECLINED");
        assertThat(store.all()).hasSize(1);
    }

    @Test
    void repeatWithAnotherAmountAnswers409AndChangesNothing() {
        charge("order-7", 150000, "tok_ok");

        assertThat(charge("order-7", 160000, "tok_ok")).hasStatus(HttpStatus.CONFLICT);

        assertThat(store.all()).singleElement().satisfies(c -> {
            assertThat(c.amount()).isEqualTo(150000);
            assertThat(c.status()).isEqualTo(ChargeStatus.CHARGED);
        });
    }

    @Test
    void repeatAfterARefundKeepsTheRefund() {
        charge("order-8", 150000, "tok_ok");
        refund("order-8");

        var again = charge("order-8", 150000, "tok_ok");

        assertThat(again).hasStatus(HttpStatus.OK);
        assertThat(again).bodyJson().extractingPath("$.status").isEqualTo("REFUNDED");
    }

    @Test
    void getReturnsTheRecord() {
        charge("order-9", 150000, "tok_ok");

        var result = get("order-9");

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(result).bodyJson().extractingPath("$.idempotencyKey").isEqualTo("order-9");
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("CHARGED");
        assertThat(result).bodyJson().extractingPath("$.amount").isEqualTo(150000);
    }

    @Test
    void getOfAChargeTheBankNeverReceivedAnswers404() {
        assertThat(get("never-seen")).hasStatus(HttpStatus.NOT_FOUND);
    }
}
