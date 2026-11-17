package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

class RateLimitTest extends E2eTest {

    @Test
    void oneBuyerSendingTooManyIsLimitedAndAnotherBuyerIsNot() throws Exception {
        int total = 200;
        Api.Category category = Api.createCategory(total);
        String abusive = "buyer-" + UUID.randomUUID();
        String polite = "buyer-" + UUID.randomUUID();
        int sent = 40;

        List<Api.Answer> answers;
        Api.Answer politeOrder;
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<List<Api.Answer>> burst = pool.submit(() -> Api.burst(abusive, category.categoryId(), sent));
            Callable<Api.Answer> otherBuyer = () -> Api.placeOnce(polite, "key-" + UUID.randomUUID(), category.categoryId(), 1);
            politeOrder = pool.submit(otherBuyer).get();
            answers = burst.get();
        }

        List<Api.Answer> accepted = answers.stream().filter(a -> a.status() == 202).toList();
        List<Api.Answer> limited = answers.stream().filter(a -> a.status() == 429).toList();
        assertThat(accepted.size() + limited.size()).as("every request was either accepted or limited").isEqualTo(sent);
        assertThat(limited).as("requests answered 429").isNotEmpty();
        assertThat(accepted).as("requests answered 202").isNotEmpty();
        assertThat(limited).as("every 429 carries Retry-After of at least one second")
                .allSatisfy(answer -> assertThat(answer.retryAfter()).isNotNull().isGreaterThanOrEqualTo(1));
        // A request the gateway refused never reached Order.
        assertThat(Db.countOrdersByBuyer(abusive)).as("orders in Order's database for the limited buyer")
                .isEqualTo(accepted.size());

        assertThat(politeOrder.status()).as("another buyer's request at the same time").isEqualTo(202);
        UUID politeOrderId = politeOrder.orderId();
        for (int i = 0; i < 5; i++) {
            assertThat(getOnce(politeOrderId, polite)).as("another buyer's reads, one after the other").isEqualTo(200);
        }

        // The limit is a pause, not a ban: after the longest Retry-After the same buyer is let in again.
        long longestWait = limited.stream().mapToLong(Api.Answer::retryAfter).max().orElseThrow();
        sleep(Duration.ofSeconds(longestWait).plusMillis(500));
        Api.Answer again = Api.placeOnce(abusive, "key-" + UUID.randomUUID(), category.categoryId(), 1);
        assertThat(again.status()).as("the limited buyer after waiting Retry-After").isEqualTo(202);

        int orders = accepted.size() + 2;
        Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(category.categoryId(), total, orders);
        summary("burst", "sent=" + sent + " accepted=" + accepted.size() + " limited=" + limited.size()
                + " retryAfterMax=" + longestWait + "s ordersOfLimitedBuyer=" + Db.countOrdersByBuyer(abusive)
                + " otherBuyerStatus=" + politeOrder.status() + " settled=" + sorted(outcome.settled()));
    }

    private static int getOnce(UUID orderId, String buyer) throws IOException {
        return Api.getOrderOnce(orderId, buyer).status();
    }

    private static void sleep(Duration duration) throws InterruptedException {
        Thread.sleep(duration);
    }
}
