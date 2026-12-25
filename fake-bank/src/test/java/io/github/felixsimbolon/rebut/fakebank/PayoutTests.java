package io.github.felixsimbolon.rebut.fakebank;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PayoutTests extends BankTestBase {

    @Test
    void aPayoutIsMadeOnceAndCanBeLookedUp() {
        assertThat(pay("resale-1", 150000, "user-a")).hasStatus(HttpStatus.CREATED);
        assertThat(pay("resale-1", 150000, "user-a")).hasStatus(HttpStatus.OK);

        assertThat(mvc.get().uri("/payouts/resale-1")).bodyJson().extractingPath("$.status").isEqualTo("PAID");
        assertThat(mvc.get().uri("/admin/payouts")).bodyJson().extractingPath("$.length()").isEqualTo(1);
    }

    @Test
    void theSameKeyForAnotherAmountOrPayeeIsRefused() {
        pay("resale-2", 150000, "user-a");

        assertThat(pay("resale-2", 1, "user-a")).hasStatus(HttpStatus.CONFLICT);
        assertThat(pay("resale-2", 150000, "user-b")).hasStatus(HttpStatus.CONFLICT);
    }

    @Test
    void incompleteRequestsAndUnknownKeysAreRefused() {
        assertThat(pay("resale-3", 0, "user-a")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(pay("resale-3", 150000, "")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(mvc.get().uri("/payouts/never-seen")).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void manyRequestsForOneKeyPayOnce() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            List<Future<Integer>> answers = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                answers.add(pool.submit(() -> pay("resale-4", 150000, "user-a").getResponse().getStatus()));
            }
            int created = 0;
            for (Future<Integer> answer : answers) {
                if (answer.get(30, TimeUnit.SECONDS) == HttpStatus.CREATED.value()) {
                    created++;
                }
            }
            assertThat(created).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aDownBankPaysNothing() {
        mvc.put().uri("/admin/mode").contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"DOWN\"}").exchange();

        assertThat(pay("resale-5", 150000, "user-a")).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(payouts.all()).isEmpty();
    }

    private MvcTestResult pay(String key, long amount, String payee) {
        String body = """
                {"idempotencyKey": "%s", "amount": %d, "payee": "%s"}
                """.formatted(key, amount, payee);
        return mvc.post().uri("/payouts").contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }
}
