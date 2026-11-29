package io.github.felixsimbolon.rebut.order.stock;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;

/** The same rules as the Lua scripts, in memory, so the decisions around them can be tested without Redis. */
class FakeStockStore implements StockStore {

    final Map<UUID, Long> counters = new HashMap<>();
    final Set<String> marks = new HashSet<>();
    final Set<UUID> categories = new HashSet<>();
    boolean down;
    boolean timeouts;
    boolean lockHeldByAnother;
    int calls;
    /** Runs once, right after the next {@link #counter} read, as a gate call landing between the read and the adjust. */
    Runnable afterCounterRead;

    private void reach() {
        calls++;
        if (down) {
            throw new StockStoreUnavailable(new IllegalStateException("redis is down"), timeouts);
        }
    }

    @Override
    public Take take(String buyerId, String idempotencyKey, UUID categoryId, int quantity, Duration markLifetime) {
        reach();
        String mark = buyerId + "/" + idempotencyKey;
        if (marks.contains(mark)) {
            return Take.KNOWN;
        }
        Long counter = counters.get(categoryId);
        if (counter == null) {
            categories.add(categoryId);
            return Take.NO_COUNTER;
        }
        if (counter - quantity < 0) {
            return Take.TURNED_AWAY;
        }
        counters.put(categoryId, counter - quantity);
        marks.add(mark);
        return Take.PASSED;
    }

    @Override
    public boolean giveBack(UUID categoryId, int quantity) {
        reach();
        return counters.computeIfPresent(categoryId, (id, counter) -> counter + quantity) != null;
    }

    @Override
    public Set<UUID> categories() {
        reach();
        return new HashSet<>(categories);
    }

    @Override
    public OptionalLong counter(UUID categoryId) {
        reach();
        Long counter = counters.get(categoryId);
        OptionalLong read = counter == null ? OptionalLong.empty() : OptionalLong.of(counter);
        if (afterCounterRead != null) {
            Runnable hook = afterCounterRead;
            afterCounterRead = null;
            hook.run();
        }
        return read;
    }

    @Override
    public boolean fill(UUID categoryId, long value) {
        reach();
        return counters.putIfAbsent(categoryId, value) == null;
    }

    @Override
    public Adjust adjust(UUID categoryId, Long expected, long delta) {
        reach();
        Long counter = counters.get(categoryId);
        if (counter == null) {
            return Adjust.MISSING;
        }
        if (expected != null && !expected.equals(counter)) {
            return Adjust.CHANGED;
        }
        counters.put(categoryId, counter + delta);
        return Adjust.APPLIED;
    }

    @Override
    public void forget(UUID categoryId) {
        reach();
        counters.remove(categoryId);
        categories.remove(categoryId);
    }

    @Override
    public boolean claimReconcile(Duration interval) {
        reach();
        return !lockHeldByAnother;
    }
}
