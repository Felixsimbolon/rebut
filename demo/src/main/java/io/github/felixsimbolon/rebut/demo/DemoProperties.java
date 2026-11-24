package io.github.felixsimbolon.rebut.demo;

import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Where the other services are on the compose network, and the limits of one rush. The limits are settings that
 * keep a click from swamping the machine; none of them comes from a measurement.
 */
@ConfigurationProperties("demo")
public record DemoProperties(
        @DefaultValue("http://gateway:8080") String gatewayUrl,
        @DefaultValue("http://gateway:9081") String managementUrl,
        @DefaultValue("http://inventory-service:8080") String inventoryUrl,
        @DefaultValue("http://fake-bank:8080") String bankUrl,
        @DefaultValue Map<String, String> metrics,
        @DefaultValue("/var/run/docker.sock") String dockerSocket,
        @DefaultValue("10s") Duration dockerTimeout,
        @DefaultValue("rebut") String composeProject,
        @DefaultValue("10m") Duration holdDuration,
        @DefaultValue("15s") Duration holdMargin,
        @DefaultValue("500ms") Duration streamInterval,
        @DefaultValue("20s") Duration botDuration,
        @DefaultValue Limits limits,
        @DefaultValue Defaults defaults,
        @DefaultValue("4") int maxTicketsPerOrder) {

    /** How long a visitor order is followed after it is placed: the hold, the margin, and time for a refund. */
    public Duration followLimit() {
        return holdDuration.plus(holdMargin).plus(Duration.ofMinutes(2));
    }

    /** Largest values a rush request may carry. */
    public record Limits(
            @DefaultValue("500") int buyers,
            @DefaultValue("1000") int tickets,
            @DefaultValue("20") int bots,
            @DefaultValue("60") int rampSeconds,
            @DefaultValue("100") int admitRate) {
    }

    /** What the page's form starts with. */
    public record Defaults(
            @DefaultValue("200") int buyers,
            @DefaultValue("60") int tickets,
            @DefaultValue("5") int bots,
            @DefaultValue("true") boolean waitingRoom,
            @DefaultValue("20") int admitRate,
            @DefaultValue("10") int rampSeconds) {
    }
}
