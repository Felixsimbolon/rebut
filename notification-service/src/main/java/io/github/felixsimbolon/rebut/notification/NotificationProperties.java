package io.github.felixsimbolon.rebut.notification;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** The values are settings, not measurements. */
@ConfigurationProperties("notification")
public record NotificationProperties(
        @DefaultValue("tickets@rebut.local") String from,
        @DefaultValue("http://localhost:8081") String inventoryUrl,
        @DefaultValue("2s") Duration inventoryTimeout) {
}
