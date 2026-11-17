package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RedisOutageTest extends E2eTest {

    @AfterEach
    void redisRunning() {
        // A failed test must not leave Redis stopped for the next one.
        Stack.start("redis");
        Stack.awaitRedis();
    }

    @Test
    void buyersKeepBuyingWhileRedisIsDownAndLimitingComesBack() {
        int total = 100;
        Api.Category category = Api.createCategory(total);
        // Every order accepted in this test, because the consistency check counts them.
        AtomicInteger accepted = new AtomicInteger();
        double failedOpenBefore = Api.gatewayCounter("gateway_ratelimit_failopen_total");

        Stack.kill("redis");

        // Ten orders in a row from one buyer: more than the write limit allows when Redis is up.
        String buyer = "buyer-" + UUID.randomUUID();
        List<UUID> orderIds = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            Api.Answer answer = placeOnceOrFail(buyer, category);
            assertThat(answer.status()).as("order %d of one buyer while Redis is down", i + 1).isEqualTo(202);
            orderIds.add(answer.orderId());
            accepted.incrementAndGet();
        }
        Api.awaitOrderStatus(orderIds.getFirst(), buyer, "HELD", Duration.ofSeconds(30));
        assertThat(Api.availableTickets(category.eventId(), category.categoryId()))
                .as("category list answers without the cache").isBetween(0, total);
        double failedOpenDuring = Api.gatewayCounter("gateway_ratelimit_failopen_total");
        assertThat(failedOpenDuring).as("requests let through because Redis could not answer")
                .isGreaterThan(failedOpenBefore);

        Stack.start("redis");
        Stack.awaitRedis();

        // The gateway looks at Redis again after a short pause, so a fresh buyer is tried until one is limited.
        AtomicInteger limitedBurst = new AtomicInteger();
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofSeconds(1)).until(() -> {
            List<Api.Answer> answers = Api.burst("buyer-" + UUID.randomUUID(), category.categoryId(), 10);
            for (Api.Answer answer : answers) {
                if (answer.status() == 202) {
                    accepted.incrementAndGet();
                }
            }
            limitedBurst.set((int) answers.stream().filter(a -> a.status() == 429).count());
            return limitedBurst.get() > 0;
        });

        Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(category.categoryId(), total, accepted.get());
        summary("redis down", "ordersWhileDown=" + orderIds.size() + " failOpenCounter=" + failedOpenBefore + "->"
                + failedOpenDuring + " limitedAfterRestart=" + limitedBurst.get() + "/10 settled=" + sorted(outcome.settled()));
    }

    private static Api.Answer placeOnceOrFail(String buyer, Api.Category category) {
        try {
            return Api.placeOnce(buyer, "key-" + UUID.randomUUID(), category.categoryId(), 1);
        } catch (IOException e) {
            throw new AssertionError("Order of " + buyer + " failed while Redis was down", e);
        }
    }
}
