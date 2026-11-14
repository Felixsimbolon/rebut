package io.github.felixsimbolon.rebut.fakebank;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

class AdminTests extends BankTestBase {

    @Test
    void modeStartsNormalAndCanBeChanged() {
        assertThat(mvc.get().uri("/admin/mode")).bodyJson().extractingPath("$.mode").isEqualTo("NORMAL");

        assertThat(setMode("DOWN")).hasStatusOk();

        assertThat(mvc.get().uri("/admin/mode")).bodyJson().extractingPath("$.mode").isEqualTo("DOWN");
    }

    @Test
    void invalidModeAnswers400() {
        assertThat(setMode("SIDEWAYS")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(mvc.put().uri("/admin/mode").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void downModeAnswers503OnEveryChargeEndpointAndChangesNothing() {
        charge("before", 150000, "tok_ok");
        setMode("DOWN");

        assertThat(charge("during", 150000, "tok_ok")).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(get("before")).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(refund("before")).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);

        setMode("NORMAL");
        assertThat(get("during")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(get("before")).bodyJson().extractingPath("$.status").isEqualTo("CHARGED");
        assertThat(store.all()).hasSize(1);
    }

    @Test
    void adminAndHealthStillWorkWhenDown() {
        setMode("DOWN");

        assertThat(mvc.get().uri("/admin/charges")).hasStatusOk();
        assertThat(mvc.get().uri("/actuator/health")).hasStatusOk();
    }

    @Test
    void listShowsEveryRecordWithItsPaymentMethod() {
        charge("a", 100, "tok_ok");
        charge("b", 200, "tok_decline");
        charge("c", 300, "tok_ok");
        refund("c");

        var result = mvc.get().uri("/admin/charges");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.length()").isEqualTo(3);
        assertThat(result).bodyJson().extractingPath("$[?(@.idempotencyKey == 'a')].status").asList().containsExactly("CHARGED");
        assertThat(result).bodyJson().extractingPath("$[?(@.idempotencyKey == 'b')].paymentMethod").asList().containsExactly("tok_decline");
        assertThat(result).bodyJson().extractingPath("$[?(@.idempotencyKey == 'c')].status").asList().containsExactly("REFUNDED");
        assertThat(result).bodyJson().extractingPath("$[?(@.idempotencyKey == 'c')].amount").asList().containsExactly(300);
    }

    @Test
    void deleteClearsEverything() {
        charge("a", 100, "tok_ok");
        charge("b", 200, "tok_decline");

        assertThat(mvc.delete().uri("/admin/charges")).hasStatus(HttpStatus.NO_CONTENT);

        assertThat(mvc.get().uri("/admin/charges")).bodyJson().extractingPath("$.length()").isEqualTo(0);
        assertThat(get("a")).hasStatus(HttpStatus.NOT_FOUND);
    }

    private org.springframework.test.web.servlet.assertj.MvcTestResult setMode(String mode) {
        return mvc.put().uri("/admin/mode").contentType(MediaType.APPLICATION_JSON)
                .content("{\"mode\": \"" + mode + "\"}").exchange();
    }
}
