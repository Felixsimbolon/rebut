package io.github.felixsimbolon.rebut.gateway.stream;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** The streams this instance holds: the cap on them, their metrics, and closing them when the gateway stops. */
@Component
public class OpenStreams {

    public enum Kind {
        ORDER, QUEUE;

        private String label() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final int max;
    private final AtomicInteger total = new AtomicInteger();
    private final Map<Kind, AtomicInteger> open = new EnumMap<>(Kind.class);
    private final Map<Kind, Counter> pushed = new EnumMap<>(Kind.class);
    private final Map<Kind, Counter> refused = new EnumMap<>(Kind.class);
    private final Set<Mailbox<?>> live = ConcurrentHashMap.newKeySet();
    private volatile boolean stopping;

    OpenStreams(StreamProperties properties, MeterRegistry registry) {
        this.max = properties.maxOpen();
        for (Kind kind : Kind.values()) {
            AtomicInteger count = new AtomicInteger();
            open.put(kind, count);
            Gauge.builder("gateway.stream.open", count, AtomicInteger::get)
                    .description("Event streams this instance holds now")
                    .tag("kind", kind.label()).register(registry);
            pushed.put(kind, Counter.builder("gateway.stream.events")
                    .description("Events written to streams, heartbeats not counted")
                    .tag("kind", kind.label()).register(registry));
            refused.put(kind, Counter.builder("gateway.stream.refused")
                    .description("Streams refused because the instance was at its cap or stopping")
                    .tag("kind", kind.label()).register(registry));
        }
    }

    /** Takes a place for one stream; false means the client has to poll. Each true needs one {@link #closed}. */
    public boolean tryOpen(Kind kind, Mailbox<?> mailbox) {
        if (total.incrementAndGet() > max || stopping) {
            total.decrementAndGet();
            refused.get(kind).increment();
            return false;
        }
        open.get(kind).incrementAndGet();
        live.add(mailbox);
        // A stop that started meanwhile may have passed over this one.
        if (stopping) {
            mailbox.close();
        }
        return true;
    }

    public void closed(Kind kind, Mailbox<?> mailbox) {
        live.remove(mailbox);
        open.get(kind).decrementAndGet();
        total.decrementAndGet();
    }

    public void pushed(Kind kind) {
        pushed.get(kind).increment();
    }

    /** Streams would otherwise hold the web server's graceful shutdown for as long as they live. */
    @EventListener(ContextClosedEvent.class)
    void stopAll() {
        stopping = true;
        live.forEach(Mailbox::close);
    }
}
