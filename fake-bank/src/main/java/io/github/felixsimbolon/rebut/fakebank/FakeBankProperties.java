package io.github.felixsimbolon.rebut.fakebank;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("fake-bank")
public record FakeBankProperties(
        @DefaultValue("5s") Duration slowDelay,
        @DefaultValue("60s") Duration noReplyHold) {
}
