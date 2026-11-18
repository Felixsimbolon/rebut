package io.github.felixsimbolon.rebut.gateway.waitingroom;

import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Marks a room sold out when Inventory's list shows no category with tickets left. This is display data only: the list
 * is cached and can lag, so it only tells waiting buyers early that waiting is pointless. It never refuses an order;
 * the database statement in Inventory still decides who gets a ticket.
 */
@Component
class SoldOutWatcher {

    private static final Logger log = LoggerFactory.getLogger(SoldOutWatcher.class);

    private final RoomStore store;
    private final InventoryCatalog catalog;
    private final WaitingRoomProperties properties;

    SoldOutWatcher(RoomStore store, InventoryCatalog catalog, WaitingRoomProperties properties) {
        this.store = store;
        this.catalog = catalog;
        this.properties = properties;
    }

    /** Reads Inventory at most once per interval for the room, whichever instance asks first. */
    void checkIfDue(String eventId) {
        if (!store.claimSoldOutCheck(eventId, properties.soldOutCheckInterval())) {
            return;
        }
        Thread.ofVirtual().name("sold-out-check").start(() -> check(eventId));
    }

    private void check(String eventId) {
        try {
            List<InventoryCatalog.Category> categories = catalog.categories(eventId);
            boolean soldOut = !categories.isEmpty() && categories.stream().allMatch(c -> c.available() == 0);
            // A flag that outlived a few missed checks would keep saying sold out after held tickets are released.
            Duration lifetime = properties.soldOutCheckInterval().multipliedBy(3);
            store.recordSoldOut(eventId, soldOut, lifetime,
                    categories.stream().map(InventoryCatalog.Category::id).toList());
        } catch (InventoryCatalog.EventNotFound | InventoryCatalog.Unavailable e) {
            log.debug("Sold out check for event {} failed: {}", eventId, e.getMessage());
        } catch (RoomUnavailable e) {
            log.debug("Sold out check for event {} could not be stored", eventId);
        }
    }
}
