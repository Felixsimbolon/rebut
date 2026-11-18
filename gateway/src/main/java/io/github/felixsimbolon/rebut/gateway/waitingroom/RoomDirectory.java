package io.github.felixsimbolon.rebut.gateway.waitingroom;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * This instance's copy of the category-to-event map in Redis. Deciding whether a category has a room must not need
 * Redis, or an outage would reach orders for events that have no room. The copy is refreshed every tick and kept as
 * it was when a refresh fails, so a category known to be roomed stays roomed (and answers 503) while Redis is away.
 * It only misses a room opened on another instance until that instance's next refresh.
 */
@Component
class RoomDirectory {

    private volatile Map<String, String> eventByCategory = Map.of();

    boolean hasRooms() {
        return !eventByCategory.isEmpty();
    }

    /** The event whose open room this category belongs to, or null when the category is not known to have one. */
    String eventOf(String categoryId) {
        return eventByCategory.get(categoryId);
    }

    void replace(Map<String, String> fromRedis) {
        eventByCategory = Map.copyOf(fromRedis);
    }

    synchronized void add(String eventId, List<String> categoryIds) {
        Map<String, String> next = new HashMap<>(eventByCategory);
        categoryIds.forEach(category -> next.put(category, eventId));
        eventByCategory = Map.copyOf(next);
    }

    synchronized void remove(String eventId) {
        Map<String, String> next = new HashMap<>(eventByCategory);
        next.values().removeIf(eventId::equals);
        eventByCategory = Map.copyOf(next);
    }
}
