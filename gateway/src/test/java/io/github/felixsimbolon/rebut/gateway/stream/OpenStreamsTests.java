package io.github.felixsimbolon.rebut.gateway.stream;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class OpenStreamsTests {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final OpenStreams streams = new OpenStreams(new StreamProperties(2, Duration.ofMinutes(5),
            Duration.ofSeconds(15), Duration.ofSeconds(30), Duration.ofSeconds(5), Duration.ofSeconds(5)), meters);

    @Test
    void theCapCountsBothKindsTogetherAndAClosedStreamGivesItsPlaceBack() {
        Mailbox<String> order = new Mailbox<>(1);
        assertThat(streams.tryOpen(OpenStreams.Kind.ORDER, order)).isTrue();
        assertThat(streams.tryOpen(OpenStreams.Kind.QUEUE, new Mailbox<>(1))).isTrue();

        assertThat(streams.tryOpen(OpenStreams.Kind.QUEUE, new Mailbox<>(1))).isFalse();
        assertThat(streams.tryOpen(OpenStreams.Kind.ORDER, new Mailbox<>(1))).isFalse();
        assertThat(open("order")).isEqualTo(1);
        assertThat(open("queue")).isEqualTo(1);
        assertThat(refused("queue")).isEqualTo(1);
        assertThat(refused("order")).isEqualTo(1);

        streams.closed(OpenStreams.Kind.ORDER, order);

        assertThat(open("order")).isZero();
        assertThat(streams.tryOpen(OpenStreams.Kind.QUEUE, new Mailbox<>(1))).isTrue();
        assertThat(open("queue")).isEqualTo(2);
    }

    @Test
    void stoppingClosesEveryStreamAndOpensNoMore() throws InterruptedException {
        Mailbox<String> open = new Mailbox<>(1);
        streams.tryOpen(OpenStreams.Kind.ORDER, open);
        open.offer("HELD");

        streams.stopAll();

        assertThat(open.closed()).isTrue();
        assertThat(open.await(Duration.ofSeconds(1).toNanos())).isNull();
        assertThat(streams.tryOpen(OpenStreams.Kind.ORDER, new Mailbox<>(1))).isFalse();
    }

    private double open(String kind) {
        return meters.get("gateway.stream.open").tag("kind", kind).gauge().value();
    }

    private double refused(String kind) {
        return meters.get("gateway.stream.refused").tag("kind", kind).counter().count();
    }
}
