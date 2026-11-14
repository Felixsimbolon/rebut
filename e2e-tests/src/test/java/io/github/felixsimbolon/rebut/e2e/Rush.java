package io.github.felixsimbolon.rebut.e2e;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Many buyers, each on a virtual thread, all held back until {@link #release()}. */
final class Rush implements AutoCloseable {

    record Placed(String buyerId, String key, int quantity, UUID orderId) {
    }

    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
    private final CountDownLatch gate = new CountDownLatch(1);
    private final List<Future<Placed>> futures = new ArrayList<>();

    Rush(UUID categoryId, int buyers, long seed) {
        Random random = new Random(seed);
        String run = UUID.randomUUID().toString().substring(0, 8);
        for (int i = 0; i < buyers; i++) {
            String buyerId = "buyer-" + run + "-" + i;
            String key = "key-" + run + "-" + i;
            int quantity = 1 + random.nextInt(4);
            futures.add(pool.submit(() -> {
                gate.await();
                return new Placed(buyerId, key, quantity, Api.placeOrder(buyerId, key, categoryId, quantity));
            }));
        }
    }

    void release() {
        gate.countDown();
    }

    List<Placed> awaitAll() {
        List<Placed> placed = new ArrayList<>();
        for (Future<Placed> future : futures) {
            try {
                placed.add(future.get());
            } catch (ExecutionException e) {
                throw new AssertionError("A buyer did not get an order accepted", e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for the buyers", e);
            }
        }
        return placed;
    }

    @Override
    public void close() {
        pool.shutdownNow();
    }
}
