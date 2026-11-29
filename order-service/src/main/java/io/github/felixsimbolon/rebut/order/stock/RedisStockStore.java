package io.github.felixsimbolon.rebut.order.stock;

import io.lettuce.core.RedisCommandTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Keys all start with {@code stock:} so they cannot meet the gateway's {@code wr:} keys or its buckets. The counters
 * and the category set get no TTL, so volatile-lru never evicts them; only the idempotency marks and the lock expire.
 */
@Component
class RedisStockStore implements StockStore {

    private static final DefaultRedisScript<String> TAKE = script("take", String.class);
    private static final DefaultRedisScript<Long> GIVE = script("give", Long.class);
    private static final DefaultRedisScript<String> ADJUST = script("adjust", String.class);

    private static final String CATEGORIES = "stock:categories";
    private static final String RECONCILE_LOCK = "stock:reconcile";

    private final StringRedisTemplate redis;

    RedisStockStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Take take(String buyerId, String idempotencyKey, UUID categoryId, int quantity, Duration markLifetime) {
        String reply = run(() -> redis.execute(TAKE,
                List.of(markKey(buyerId, idempotencyKey), counterKey(categoryId), CATEGORIES),
                Integer.toString(quantity), Long.toString(markLifetime.toMillis()), categoryId.toString()));
        return Take.valueOf(reply);
    }

    @Override
    public boolean giveBack(UUID categoryId, int quantity) {
        Long applied = run(() -> redis.execute(GIVE, List.of(counterKey(categoryId)), Integer.toString(quantity)));
        return applied != null && applied == 1;
    }

    @Override
    public Set<UUID> categories() {
        Set<String> members = run(() -> redis.opsForSet().members(CATEGORIES));
        return members == null ? Set.of() : members.stream().map(UUID::fromString).collect(Collectors.toSet());
    }

    @Override
    public OptionalLong counter(UUID categoryId) {
        String value = run(() -> redis.opsForValue().get(counterKey(categoryId)));
        return value == null ? OptionalLong.empty() : OptionalLong.of(Long.parseLong(value));
    }

    @Override
    public boolean fill(UUID categoryId, long value) {
        return Boolean.TRUE.equals(run(() -> redis.opsForValue().setIfAbsent(counterKey(categoryId), Long.toString(value))));
    }

    @Override
    public Adjust adjust(UUID categoryId, Long expected, long delta) {
        String reply = run(() -> redis.execute(ADJUST, List.of(counterKey(categoryId)),
                expected == null ? "" : Long.toString(expected), Long.toString(delta)));
        return Adjust.valueOf(reply);
    }

    @Override
    public void forget(UUID categoryId) {
        run(() -> {
            redis.delete(counterKey(categoryId));
            return redis.opsForSet().remove(CATEGORIES, categoryId.toString());
        });
    }

    @Override
    public boolean claimReconcile(Duration interval) {
        return Boolean.TRUE.equals(run(() -> redis.opsForValue().setIfAbsent(RECONCILE_LOCK, "1", interval)));
    }

    private static <T> T run(Supplier<T> call) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            throw new StockStoreUnavailable(e, isCommandTimeout(e));
        }
    }

    /** A command that sat past the timeout, as opposed to a refused or lost connection. */
    private static boolean isCommandTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof QueryTimeoutException || t instanceof RedisCommandTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private static String counterKey(UUID categoryId) {
        return "stock:category:" + categoryId;
    }

    /** The buyer's length goes first so two different buyer and key pairs cannot spell the same key. */
    private static String markKey(String buyerId, String idempotencyKey) {
        return "stock:key:" + buyerId.length() + ":" + buyerId + ":" + idempotencyKey;
    }

    private static <T> DefaultRedisScript<T> script(String name, Class<T> resultType) {
        DefaultRedisScript<T> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("stockgate/" + name + ".lua"));
        script.setResultType(resultType);
        return script;
    }
}
