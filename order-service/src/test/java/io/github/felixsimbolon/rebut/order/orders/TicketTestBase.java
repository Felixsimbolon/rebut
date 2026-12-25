package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldConfirmed;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Gets a buyer to real tickets the way the services would, through the events Order listens to. */
abstract class TicketTestBase extends KafkaTestBase {

    static final UUID EVENT = UUID.fromString("00000000-0000-7000-8000-0000000000e1");
    static final long FACE_VALUE = 150_000L;

    /** A confirmed order of two numbered seats for this buyer, and its two ticket ids in seat order. */
    List<UUID> ticketsOf(String buyer) {
        UUID order = confirmedOrder(buyer);
        return jdbc.sql("SELECT id FROM ticket WHERE order_id = :id ORDER BY unit").param("id", order)
                .query(UUID.class).list();
    }

    UUID confirmedOrder(String buyer) {
        UUID order = place(buyer, "key-" + UUID.randomUUID(), 2);
        publish(new TicketsHeld(UUID.randomUUID(), order, Instant.now().plus(10, ChronoUnit.MINUTES),
                2 * FACE_VALUE, List.of("Floor A1", "Floor A2"), EVENT));
        awaitStatus(order, OrderStatus.HELD);
        assertThat(postAs(buyer, "/orders/" + order + "/pay", "{\"paymentMethod\":\"tok_ok\"}"))
                .hasStatus(HttpStatus.ACCEPTED);
        publish(new PaymentSucceeded(UUID.randomUUID(), order));
        // The two events are on different topics, and a HoldConfirmed that overtakes the payment is ignored.
        awaitStatus(order, OrderStatus.CONFIRMING);
        publish(new HoldConfirmed(UUID.randomUUID(), order));
        awaitStatus(order, OrderStatus.CONFIRMED);
        return order;
    }

    MvcTestResult postAs(String buyer, String uri, String body) {
        var request = mvc.post().uri(uri).header("X-Buyer-Id", buyer);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return request.exchange();
    }

    MvcTestResult getAs(String buyer, String uri) {
        return mvc.get().uri(uri).header("X-Buyer-Id", buyer).exchange();
    }

    static <T> T read(MvcTestResult result, String path) {
        return JsonPath.read(new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8), path);
    }

    String ownerOf(UUID ticket) {
        return jdbc.sql("SELECT owner_id FROM ticket WHERE id = :id").param("id", ticket).query(String.class).single();
    }

    String ticketStatusOf(UUID ticket) {
        return jdbc.sql("SELECT status FROM ticket WHERE id = :id").param("id", ticket).query(String.class).single();
    }

    /** Runs the calls at the same moment; no call may take longer than 30 seconds, so a deadlock fails the test. */
    static <T> List<T> together(List<Callable<T>> calls) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> call : calls) {
                futures.add(pool.submit(() -> {
                    if (!start.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("The start signal never came");
                    }
                    return call.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(Duration.ofSeconds(30).toSeconds(), TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
