package io.github.felixsimbolon.rebut.inventory.catalog;

import io.github.felixsimbolon.rebut.inventory.InventoryProperties;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.Category;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository.SeatView;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Short-lived copies of what the buyer-facing page reads: an event's category list and a reserved category's seat
 * map. Counts and seat states in them may be stale; nothing that sells tickets reads them. Any Redis failure falls
 * back to the loader.
 */
@Component
class CategoryCache {

    private static final Logger log = LoggerFactory.getLogger(CategoryCache.class);
    private static final TypeReference<List<Category>> CATEGORIES = new TypeReference<>() {
    };
    private static final TypeReference<List<SeatView>> SEATS = new TypeReference<>() {
    };
    private static final long WARN_EVERY_NANOS = Duration.ofSeconds(30).toNanos();

    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final Duration ttl;
    private final Duration seatMapTtl;
    private final Counter hit;
    private final Counter miss;
    private final Counter seatHit;
    private final Counter seatMiss;
    private final Counter error;
    private final AtomicLong lastWarn = new AtomicLong(System.nanoTime() - WARN_EVERY_NANOS);

    CategoryCache(StringRedisTemplate redis, JsonMapper json, InventoryProperties properties, MeterRegistry metrics) {
        this.redis = redis;
        this.json = json;
        this.ttl = properties.categoryCache().ttl();
        this.seatMapTtl = properties.seatMapCache().ttl();
        this.hit = outcome(metrics, "inventory.category_cache", "hit");
        this.miss = outcome(metrics, "inventory.category_cache", "miss");
        this.error = outcome(metrics, "inventory.category_cache", "error");
        this.seatHit = outcome(metrics, "inventory.seat_map_cache", "hit");
        this.seatMiss = outcome(metrics, "inventory.seat_map_cache", "miss");
    }

    List<Category> getOrLoad(UUID eventId, Supplier<List<Category>> loader) {
        return getOrLoad(key(eventId), CATEGORIES, ttl, hit, miss, loader);
    }

    List<SeatView> seatMap(UUID eventId, UUID categoryId, Supplier<List<SeatView>> loader) {
        return getOrLoad(seatKey(eventId, categoryId), SEATS, seatMapTtl, seatHit, seatMiss, loader);
    }

    private <T> T getOrLoad(String key, TypeReference<T> type, Duration lifetime, Counter hits, Counter misses,
            Supplier<T> loader) {
        try {
            String cached = redis.opsForValue().get(key);
            if (cached != null) {
                T value = json.readValue(cached, type);
                hits.increment();
                return value;
            }
        } catch (RuntimeException e) {
            failed("read", e);
            return loader.get();
        }
        misses.increment();
        T fresh = loader.get();
        try {
            redis.opsForValue().set(key, json.writeValueAsString(fresh), lifetime);
        } catch (RuntimeException e) {
            failed("write", e);
        }
        return fresh;
    }

    /** Without this a new category would stay invisible until the entry expires. */
    void evict(UUID eventId) {
        delete(key(eventId));
    }

    void evictSeatMap(UUID eventId, UUID categoryId) {
        delete(seatKey(eventId, categoryId));
    }

    private void delete(String key) {
        try {
            redis.delete(key);
        } catch (RuntimeException e) {
            failed("evict", e);
        }
    }

    private static String key(UUID eventId) {
        return "inventory:categories:" + eventId;
    }

    private static String seatKey(UUID eventId, UUID categoryId) {
        return "inventory:seats:" + eventId + ":" + categoryId;
    }

    private void failed(String action, RuntimeException e) {
        error.increment();
        long now = System.nanoTime();
        long last = lastWarn.get();
        if (now - last >= WARN_EVERY_NANOS && lastWarn.compareAndSet(last, now)) {
            log.warn("Category cache {} failed, serving from the database: {}", action, e.toString());
        }
    }

    private static Counter outcome(MeterRegistry metrics, String name, String outcome) {
        return Counter.builder(name)
                .description("Reads by cache outcome")
                .tag("outcome", outcome)
                .register(metrics);
    }
}
