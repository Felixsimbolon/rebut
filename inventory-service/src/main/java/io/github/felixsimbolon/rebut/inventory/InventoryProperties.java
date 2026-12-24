package io.github.felixsimbolon.rebut.inventory;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Placeholder defaults until the stage 5 load test gives real numbers. */
@ConfigurationProperties("inventory")
public record InventoryProperties(
        @DefaultValue("4") int maxTicketsPerOrder,
        @DefaultValue("10m") Duration holdDuration,
        @DefaultValue Sweeper sweeper,
        @DefaultValue CategoryCache categoryCache,
        @DefaultValue SeatMapCache seatMapCache) {

    /** How long the event page may show a remaining count from Redis instead of the database. */
    public record CategoryCache(@DefaultValue("5s") Duration ttl) {
    }

    /** The same for a seat map. Shorter, because a buyer picks seats by it. */
    public record SeatMapCache(@DefaultValue("1s") Duration ttl) {
    }

    public record Sweeper(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("1s") Duration interval,
            @DefaultValue("500") int batchSize) {
    }
}
