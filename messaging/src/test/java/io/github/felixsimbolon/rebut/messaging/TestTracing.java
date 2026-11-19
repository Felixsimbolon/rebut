package io.github.felixsimbolon.rebut.messaging;

import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelPropagator;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.micrometer.tracing.propagation.Propagator;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;

/** Real Micrometer tracing over the OpenTelemetry SDK with W3C propagation, finished spans kept in memory. */
public final class TestTracing {

    public final InMemorySpanExporter spans = InMemorySpanExporter.create();
    public final Tracer tracer;
    public final Propagator propagator;
    public final Traces traces;

    public TestTracing() {
        SdkTracerProvider provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build();
        OpenTelemetrySdk sdk = OpenTelemetrySdk.builder().setTracerProvider(provider)
                .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance())).build();
        io.opentelemetry.api.trace.Tracer otel = sdk.getTracer("test");
        this.tracer = new OtelTracer(otel, new OtelCurrentTraceContext(), event -> {
        });
        this.propagator = new OtelPropagator(sdk.getPropagators(), otel);
        this.traces = new Traces(tracer, propagator);
    }

    /** The trace id part of a traceparent. */
    public static String traceId(String traceparent) {
        return traceparent.split("-")[1];
    }

    /** The span id part of a traceparent. */
    public static String spanId(String traceparent) {
        return traceparent.split("-")[2];
    }
}
