package io.github.felixsimbolon.rebut.gateway.stream;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The Server-Sent Event streams. Every value is a setting, not a measurement.
 *
 * @param maxOpen       streams one gateway instance holds at once, both kinds together; above it 503 and the client polls
 * @param lifetime      longest one stream stays open before the server ends it and the client connects again
 * @param heartbeat     longest a stream stays silent before a comment goes out, which also finds a client that left
 * @param quietReread   an order stream that heard nothing for this long reads the order again, in case a message was lost
 * @param retryAfter    Retry-After sent when a stream is refused
 * @param orderTimeout  longest one read of an order may take
 */
@ConfigurationProperties("gateway.stream")
public record StreamProperties(
        @DefaultValue("2000") int maxOpen,
        @DefaultValue("5m") Duration lifetime,
        @DefaultValue("15s") Duration heartbeat,
        @DefaultValue("30s") Duration quietReread,
        @DefaultValue("5s") Duration retryAfter,
        @DefaultValue("5s") Duration orderTimeout) {
}
