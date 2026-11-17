package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** What every scenario already checks about notifications, here with the Notification service killed in the middle. */
class NotificationTest extends E2eTest {

    private record Buyer(String id, UUID orderId, String finalStatus) {
    }

    @AfterEach
    void notificationRunning() {
        Stack.start("notification-service");
        Stack.awaitHealthy(Stack.NOTIFICATION);
    }

    @Test
    void jobsWaitingWhileNotificationIsDownAreDeliveredOnceAfterItStarts() throws Exception {
        int total = 50;
        Api.Category category = Api.createCategory(total);

        List<Buyer> before = buyersPay(category, List.of("tok_ok", "tok_ok", "tok_ok", "tok_ok", "tok_decline"));
        Set<UUID> beforeIds = before.stream().map(Buyer::orderId).collect(Collectors.toSet());
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofSeconds(1))
                .until(() -> Db.notificationKinds(beforeIds).size() == before.size());

        Stack.kill("notification-service");
        List<Buyer> during = buyersPay(category, List.of("tok_ok", "tok_ok", "tok_ok", "tok_ok", "tok_ok", "tok_ok",
                "tok_ok", "tok_ok", "tok_decline", "tok_decline"));
        Set<UUID> duringIds = during.stream().map(Buyer::orderId).collect(Collectors.toSet());
        // Time for the jobs to be published; nobody is there to take them.
        Thread.sleep(Duration.ofSeconds(5));
        assertThat(Db.notificationKinds(duringIds)).as("notifications recorded while the service is down").isEmpty();

        Stack.start("notification-service");
        Stack.awaitHealthy(Stack.NOTIFICATION);

        int orders = before.size() + during.size();
        Consistency.Outcome outcome = Consistency.assertSettledAndConsistent(category.categoryId(), total, orders);

        Map<UUID, Set<String>> kinds = Db.notificationKinds(
                Stream.concat(beforeIds.stream(), duringIds.stream()).toList());
        for (Buyer buyer : Stream.concat(before.stream(), during.stream()).toList()) {
            assertThat(kinds.get(buyer.orderId())).as("notifications of %s order %s", buyer.finalStatus(), buyer.orderId())
                    .containsExactly(buyer.finalStatus());
        }
        summary("kill notification", "ordersBefore=" + before.size() + " ordersWhileDown=" + during.size()
                + " noneRecordedWhileDown=true allDeliveredAfterStart=true settled=" + sorted(outcome.settled()));
    }

    /** Each buyer places an order, waits for HELD and pays; returns once every order has its final status. */
    private static List<Buyer> buyersPay(Api.Category category, List<String> paymentMethods) throws Exception {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Buyer>> futures = new ArrayList<>();
            for (String method : paymentMethods) {
                futures.add(pool.submit(() -> {
                    String buyer = "buyer-" + UUID.randomUUID();
                    UUID orderId = Api.placeOrder(buyer, "key-" + UUID.randomUUID(), category.categoryId(), 1);
                    Api.awaitOrderStatus(orderId, buyer, "HELD", Duration.ofSeconds(30));
                    Api.pay(orderId, buyer, method);
                    String finalStatus = method.equals("tok_ok") ? "CONFIRMED" : "PAYMENT_FAILED";
                    Api.awaitOrderStatus(orderId, buyer, finalStatus, Duration.ofSeconds(30));
                    return new Buyer(buyer, orderId, finalStatus);
                }));
            }
            List<Buyer> buyers = new ArrayList<>();
            for (Future<Buyer> future : futures) {
                try {
                    buyers.add(future.get());
                } catch (ExecutionException e) {
                    throw new AssertionError("A buyer did not reach its final status", e.getCause());
                }
            }
            return buyers;
        }
    }
}
