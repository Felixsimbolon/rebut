package io.github.felixsimbolon.rebut.order.tickets;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings, not measurements. claimExpiry is how long a transfer's claim code works; sweepInterval is how often
 * codes past it are turned back into ordinary tickets.
 */
@ConfigurationProperties("order.tickets")
public record TicketProperties(@DefaultValue("24h") Duration claimExpiry, @DefaultValue("5s") Duration sweepInterval) {
}
