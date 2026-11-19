package io.github.felixsimbolon.rebut.payment.bank;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelPropagator;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The bank sees the caller's trace: a traceparent whose trace id is the caller's and whose span id is the call's own. */
class BankClientTracingTests {

    private final InMemorySpanExporter spans = InMemorySpanExporter.create();
    private final AtomicReference<String> traceparentAtBank = new AtomicReference<>();
    private HttpServer bank;
    private Tracer tracer;
    private BankClient client;

    @BeforeEach
    void start() throws IOException {
        bank = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        bank.createContext("/", exchange -> {
            traceparentAtBank.set(exchange.getRequestHeaders().getFirst("traceparent"));
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(201, -1);
            exchange.close();
        });
        bank.start();

        SdkTracerProvider provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build();
        OpenTelemetrySdk sdk = OpenTelemetrySdk.builder().setTracerProvider(provider)
                .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance())).build();
        io.opentelemetry.api.trace.Tracer otel = sdk.getTracer("test");
        tracer = new OtelTracer(otel, new OtelCurrentTraceContext(), event -> {
        });
        client = new BankClient(HttpClient.newHttpClient(), URI.create("http://127.0.0.1:" + bank.getAddress().getPort()),
                Duration.ofSeconds(2), CircuitBreaker.ofDefaults("bank-trace-test"), Retry.ofDefaults("bank-trace-test"),
                JsonMapper.builder().build(), new SimpleMeterRegistry(), tracer, new OtelPropagator(sdk.getPropagators(), otel));
    }

    @AfterEach
    void stop() {
        bank.stop(0);
    }

    @Test
    void theChargeCarriesTheCurrentTraceToTheBank() {
        Span caller = tracer.nextSpan().name("caller").start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(caller)) {
            assertThat(client.charge(UUID.randomUUID(), 1000, "tok_ok")).isEqualTo(BankClient.ChargeResult.CHARGED);
        } finally {
            caller.end();
        }

        SpanData call = spans.getFinishedSpanItems().stream().filter(s -> s.getName().equals("bank charge")).findFirst().orElseThrow();
        assertThat(call.getTraceId()).isEqualTo(caller.context().traceId());
        assertThat(call.getParentSpanId()).isEqualTo(caller.context().spanId());
        // The flags byte is 01, or 03 when the SDK also marks the trace id as random.
        assertThat(traceparentAtBank.get()).matches("00-" + call.getTraceId() + "-" + call.getSpanId() + "-0[13]");
    }

    @Test
    void withoutACurrentTraceTheCallStartsOne() {
        client.lookup(UUID.randomUUID());

        assertThat(traceparentAtBank.get()).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[13]");
    }
}
