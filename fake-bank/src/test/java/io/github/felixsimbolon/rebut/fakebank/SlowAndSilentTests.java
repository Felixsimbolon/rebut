package io.github.felixsimbolon.rebut.fakebank;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.fakebank.charge.ChargeStatus;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class SlowAndSilentTests extends BankTestBase {

    @Test
    void slowChargeShowsProcessingWhileTheRequestWaitsThenIsCharged() throws Exception {
        CompletableFuture<MvcTestResult> post = CompletableFuture.supplyAsync(() -> charge("slow-1", 150000, "tok_slow"));

        waitUntilStatus("slow-1", "PROCESSING");
        assertThat(post).isNotDone();

        MvcTestResult result = post.get();
        assertThat(result).hasStatus(HttpStatus.CREATED);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("CHARGED");
        assertThat(get("slow-1")).bodyJson().extractingPath("$.status").isEqualTo("CHARGED");
    }

    @Test
    void repeatAndRefundWhileProcessingDoNotChargeOrRefund() throws Exception {
        CompletableFuture<MvcTestResult> post = CompletableFuture.supplyAsync(() -> charge("slow-2", 150000, "tok_slow"));
        waitUntilStatus("slow-2", "PROCESSING");

        var repeat = charge("slow-2", 150000, "tok_slow");
        assertThat(repeat).hasStatus(HttpStatus.OK);
        assertThat(repeat).bodyJson().extractingPath("$.status").isEqualTo("PROCESSING");
        assertThat(refund("slow-2")).hasStatus(HttpStatus.CONFLICT);

        assertThat(post.get()).hasStatus(HttpStatus.CREATED);
        assertThat(store.all()).hasSize(1);
        assertThat(store.all().getFirst().status()).isEqualTo(ChargeStatus.CHARGED);
    }

    @Test
    void noReplyChargeIsRecordedAsChargedButNeverAnswersSuccess() {
        long start = System.nanoTime();
        var result = charge("silent-1", 150000, "tok_no_reply");
        Duration waited = Duration.ofNanos(System.nanoTime() - start);

        assertThat(waited).isGreaterThanOrEqualTo(Duration.ofMillis(250));
        assertThat(result.getResponse().getStatus()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT.value());
        assertThat(get("silent-1")).bodyJson().extractingPath("$.status").isEqualTo("CHARGED");
    }

    @Test
    void noReplyChargeIsAlreadyChargedWhileTheRequestIsHeld() throws Exception {
        CompletableFuture<MvcTestResult> post = CompletableFuture.supplyAsync(() -> charge("silent-2", 150000, "tok_no_reply"));

        waitUntilStatus("silent-2", "CHARGED");
        assertThat(post).isNotDone();

        assertThat(post.get().getResponse().getStatus()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT.value());
    }

    private void waitUntilStatus(String key, String expected) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            MvcTestResult result = get(key);
            if (result.getResponse().getStatus() == 200
                    && result.getResponse().getContentAsString().contains("\"" + expected + "\"")) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("Charge " + key + " never showed " + expected);
    }
}
