package io.github.felixsimbolon.rebut.demo.identity;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param url           identity's address on the compose network
 * @param refreshMargin a token this close to its expiry is replaced before it is used; a starting value
 */
@ConfigurationProperties("demo.identity")
public record IdentityProperties(
        @DefaultValue("http://identity-service:8080") String url,
        @DefaultValue("1m") Duration refreshMargin) {
}
