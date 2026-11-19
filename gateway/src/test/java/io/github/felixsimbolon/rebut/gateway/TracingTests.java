package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.io.IOException;
import java.net.ServerSocket;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * A request that carries a W3C traceparent reaches the service in the same trace, as a new span of the gateway.
 * Needs no Docker: Redis points at a closed port, so the limiter lets everything through, and the upstream is a stub.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.tracing.sampling.probability=1.0")
@Import(TracingTests.Spans.class)
class TracingTests {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String CALLER_SPAN_ID = "00f067aa0ba902b7";
    private static final StubUpstream ORDER = new StubUpstream("order", false);
    private static final StubUpstream INVENTORY = new StubUpstream("inventory", false);

    @TestConfiguration(proxyBeanMethods = false)
    static class Spans {

        @Bean
        InMemorySpanExporter spanExporter() {
            return InMemorySpanExporter.create();
        }

        @Bean
        SpanProcessor spanProcessor(InMemorySpanExporter exporter) {
            return SimpleSpanProcessor.create(exporter);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        registry.add("gateway.order-url", ORDER::url);
        registry.add("gateway.inventory-url", INVENTORY::url);
        registry.add("spring.data.redis.host", () -> "localhost");
        registry.add("spring.data.redis.port", () -> closedPort);
    }

    @AfterAll
    static void stopStubs() {
        ORDER.close();
        INVENTORY.close();
    }

    @Value("${local.server.port}")
    int port;

    @Autowired
    InMemorySpanExporter spans;

    @Test
    void theServiceReceivesATraceparentOfTheCallersTrace() {
        ORDER.reset();

        new Http(port).get("/orders/abc", "X-Buyer-Id", "trace-buyer",
                "traceparent", "00-" + TRACE_ID + "-" + CALLER_SPAN_ID + "-01");

        String forwarded = ORDER.received().getFirst().headers().get("traceparent");
        assertThat(forwarded).startsWith("00-" + TRACE_ID + "-").doesNotContain(CALLER_SPAN_ID);
        assertThat(spans.getFinishedSpanItems()).extracting(SpanData::getTraceId).contains(TRACE_ID);
    }
}
