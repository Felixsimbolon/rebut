package io.github.felixsimbolon.rebut.messaging;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Carries a trace across a message. The outbox stores the W3C traceparent of the span that wrote the row, the relay
 * sends it as a header, and a consumer runs its work in a span that is a child of it. A message without the header
 * is handled in a trace of its own.
 */
public class Traces {

    /** Header name on Kafka records and RabbitMQ messages, and column name on the outbox. */
    public static final String HEADER = "traceparent";

    private final Tracer tracer;
    private final Propagator propagator;

    public Traces(Tracer tracer, Propagator propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    /** For a service or a test with no tracing: nothing is stored and consumers start no span. */
    public static Traces disabled() {
        return new Traces(Tracer.NOOP, Propagator.NOOP);
    }

    /** The traceparent of the span in scope now, or null when there is none. */
    public String current() {
        Span span = tracer.currentSpan();
        if (span == null) {
            return null;
        }
        Map<String, String> carrier = new HashMap<>();
        propagator.inject(span.context(), carrier, Map::put);
        return carrier.get(HEADER);
    }

    /** Runs the work in a consumer span that continues the given trace; null or blank starts a new one. */
    public void continueFrom(String spanName, String traceparent, Runnable work) {
        Span.Builder builder = traceparent == null || traceparent.isBlank()
                ? tracer.spanBuilder()
                : propagator.extract(Map.of(HEADER, traceparent), Map::get);
        Span span = builder.name(spanName).kind(Span.Kind.CONSUMER).start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            work.run();
        } catch (RuntimeException | Error e) {
            span.error(e);
            throw e;
        } finally {
            span.end();
        }
    }

    /** Kafka header values are bytes. */
    public void continueFrom(String spanName, byte[] traceparent, Runnable work) {
        continueFrom(spanName, traceparent == null ? null : new String(traceparent, StandardCharsets.UTF_8), work);
    }
}
