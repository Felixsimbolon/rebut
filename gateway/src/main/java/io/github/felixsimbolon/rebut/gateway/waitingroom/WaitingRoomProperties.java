package io.github.felixsimbolon.rebut.gateway.waitingroom;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/**
 * Values come from application.yml.
 *
 * @param tick                    how often the admitter runs; one instance admits per room per tick
 * @param defaultRate             buyers admitted per second when the admin opens a room without a rate
 * @param defaultTokenWindow      how long an admission token works when the admin does not say
 * @param defaultAbandonAfter     how long a waiting buyer may go without polling before being dropped, when the admin does not say
 * @param soldOutCheckInterval    longest a room goes without reading Inventory's category list, across all instances
 * @param inventoryTimeout        longest one read of Inventory's category list may take
 * @param retryAfter              Retry-After sent with a 503 when Redis is not answering
 * @param redisTimeout            longest one room command waits for Redis before the room answers 503; separate from the rate limit's
 * @param maxPollSeconds          longest a waiting buyer is told to wait before polling again
 * @param sweepLimit              most abandoned buyers removed from one room in one tick, so one tick cannot hold Redis for long
 * @param maxOrderBody            largest POST body read while a room is open, to find the category in it
 */
@ConfigurationProperties("gateway.waiting-room")
public record WaitingRoomProperties(Duration tick, int defaultRate, Duration defaultTokenWindow,
        Duration defaultAbandonAfter, Duration soldOutCheckInterval, Duration inventoryTimeout, Duration retryAfter,
        Duration redisTimeout, int maxPollSeconds, int sweepLimit, DataSize maxOrderBody) {
}
