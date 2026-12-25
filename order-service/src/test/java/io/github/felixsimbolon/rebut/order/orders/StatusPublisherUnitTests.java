package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

class StatusPublisherUnitTests {

    private static final UUID ORDER = UUID.fromString("00000000-0000-7000-8000-000000000042");
    private static final String PAID = "{\"orderId\":\"" + ORDER + "\",\"status\":\"PAYING\"}";

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private StatusPublisher publisher = publisher(100);

    @AfterEach
    void stop() throws InterruptedException {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        publisher.close();
    }

    @Test
    void aChangeIsSentOnlyAfterTheCommit() throws InterruptedException {
        TransactionSynchronizationManager.initSynchronization();

        publisher.afterCommit(ORDER, OrderStatus.PAYING);
        Thread.sleep(100);
        verify(redis, never()).convertAndSend(anyString(), any());

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

        verify(redis, timeout(2000)).convertAndSend("order:status", PAID);
    }

    @Test
    void aRolledBackChangeIsNeverSent() throws InterruptedException {
        TransactionSynchronizationManager.initSynchronization();
        publisher.afterCommit(ORDER, OrderStatus.PAYING);

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        publisher.close();

        verify(redis, never()).convertAndSend(anyString(), any());
    }

    @Test
    void aRedisFailureIsCountedAndNothingIsThrown() {
        doThrow(new RedisConnectionFailureException("down")).when(redis).convertAndSend(anyString(), any());

        assertThatCode(() -> publisher.afterCommit(ORDER, OrderStatus.PAYING)).doesNotThrowAnyException();

        await().atMost(Duration.ofSeconds(2)).until(() -> count("failed") == 1);
    }

    @Test
    void aStuckRedisFillsTheQueueAndTheRestIsDroppedWithoutBlockingTheCaller() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        when(redis.convertAndSend(anyString(), any())).thenAnswer(call -> {
            release.await();
            return 0L;
        });
        publisher = publisher(1);

        long started = System.nanoTime();
        for (int i = 0; i < 10; i++) {
            publisher.afterCommit(ORDER, OrderStatus.PAYING);
        }

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(1));
        // One is being sent and one waits; the other eight are dropped.
        await().atMost(Duration.ofSeconds(2)).until(() -> count("dropped") == 8);
        release.countDown();
        await().atMost(Duration.ofSeconds(2)).until(() -> count("published") == 2);
    }

    private StatusPublisher publisher(int capacity) {
        return new StatusPublisher(redis, new JsonMapper(), new StatusPushProperties(capacity), meters);
    }

    private double count(String outcome) {
        return meters.counter("order.status_push", "outcome", outcome).count();
    }
}
