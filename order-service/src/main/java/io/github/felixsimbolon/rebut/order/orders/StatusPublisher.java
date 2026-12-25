package io.github.felixsimbolon.rebut.order.orders;

import io.github.felixsimbolon.rebut.contracts.Channels;
import io.github.felixsimbolon.rebut.contracts.order.OrderStatusChanged;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tells the gateways over Redis pub/sub that an order changed status, once the change has committed. The database stays
 * the truth, so a message that is lost, dropped or late only makes a buyer's page update later. One thread of its own
 * sends, in commit order, so a slow or absent Redis never holds up a purchase.
 */
@Component
class StatusPublisher {

    private static final Logger log = LoggerFactory.getLogger(StatusPublisher.class);

    private static final Duration WARN_EVERY = Duration.ofSeconds(30);

    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final ThreadPoolExecutor sender;
    private final Counter published;
    private final Counter failed;
    private final Counter dropped;
    private final AtomicLong nextWarnNanos = new AtomicLong(System.nanoTime());

    StatusPublisher(StringRedisTemplate redis, JsonMapper json, StatusPushProperties properties,
            MeterRegistry metrics) {
        this.redis = redis;
        this.json = json;
        published = counter(metrics, "published");
        failed = counter(metrics, "failed");
        dropped = counter(metrics, "dropped");
        sender = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(properties.queueCapacity()),
                Thread.ofVirtual().name("order-status-push").factory(),
                (task, executor) -> dropped.increment());
    }

    /** Sends when the current transaction commits, or now when there is none; nothing on rollback. Never throws. */
    void afterCommit(UUID orderId, OrderStatus status) {
        OrderStatusChanged change = new OrderStatusChanged(orderId, status.name());
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            send(change);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                send(change);
            }
        });
    }

    private void send(OrderStatusChanged change) {
        sender.execute(() -> {
            try {
                redis.convertAndSend(Channels.ORDER_STATUS, json.writeValueAsString(change));
                published.increment();
            } catch (RuntimeException e) {
                failed.increment();
                long now = System.nanoTime();
                long next = nextWarnNanos.get();
                if (now - next >= 0 && nextWarnNanos.compareAndSet(next, now + WARN_EVERY.toNanos())) {
                    log.warn("Could not publish the status of order {}, its pages update later: {}",
                            change.orderId(), e.toString());
                }
            }
        });
    }

    @PreDestroy
    void close() throws InterruptedException {
        sender.shutdown();
        sender.awaitTermination(2, TimeUnit.SECONDS);
    }

    private static Counter counter(MeterRegistry metrics, String outcome) {
        return Counter.builder("order.status_push")
                .description("Status changes sent to Redis for the gateways' streams, by what became of them")
                .tag("outcome", outcome)
                .register(metrics);
    }
}
