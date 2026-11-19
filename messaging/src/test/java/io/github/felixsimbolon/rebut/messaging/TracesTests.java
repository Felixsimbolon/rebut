package io.github.felixsimbolon.rebut.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class TracesTests {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String PARENT_SPAN_ID = "00f067aa0ba902b7";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-" + PARENT_SPAN_ID + "-01";

    private final TestTracing tracing = new TestTracing();

    @Test
    void thereIsNoTraceparentWithoutASpanInScope() {
        assertThat(tracing.traces.current()).isNull();
    }

    @Test
    void theTraceparentIsThatOfTheSpanInScope() {
        Span span = tracing.tracer.nextSpan().name("write").start();
        try (Tracer.SpanInScope ignored = tracing.tracer.withSpan(span)) {
            String traceparent = tracing.traces.current();

            assertThat(TestTracing.traceId(traceparent)).isEqualTo(span.context().traceId());
            assertThat(TestTracing.spanId(traceparent)).isEqualTo(span.context().spanId());
        } finally {
            span.end();
        }
    }

    @Test
    void aConsumerSpanContinuesTheTraceOfTheHeader() {
        AtomicReference<String> insideWork = new AtomicReference<>();

        tracing.traces.continueFrom("inventory.events process", TRACEPARENT, () -> insideWork.set(tracing.traces.current()));

        assertThat(TestTracing.traceId(insideWork.get())).isEqualTo(TRACE_ID);
        SpanData consumer = tracing.spans.getFinishedSpanItems().getFirst();
        assertThat(consumer.getName()).isEqualTo("inventory.events process");
        assertThat(consumer.getTraceId()).isEqualTo(TRACE_ID);
        assertThat(consumer.getParentSpanId()).isEqualTo(PARENT_SPAN_ID);
    }

    @Test
    void aKafkaHeaderGivenAsBytesIsReadTheSame() {
        tracing.traces.continueFrom("payment.commands process", TRACEPARENT.getBytes(StandardCharsets.UTF_8), () -> {
        });

        assertThat(tracing.spans.getFinishedSpanItems().getFirst().getTraceId()).isEqualTo(TRACE_ID);
    }

    @Test
    void aMessageWithoutTheHeaderIsHandledInATraceOfItsOwn() {
        AtomicReference<String> insideWork = new AtomicReference<>();

        tracing.traces.continueFrom("old row", (String) null, () -> insideWork.set(tracing.traces.current()));
        tracing.traces.continueFrom("blank", " ", () -> {
        });

        assertThat(TestTracing.traceId(insideWork.get())).isNotEqualTo(TRACE_ID);
        assertThat(tracing.spans.getFinishedSpanItems()).hasSize(2)
                .allSatisfy(span -> assertThat(span.getParentSpanId()).isEqualTo("0000000000000000"));
    }

    @Test
    void aFailureIsRecordedOnTheSpanAndRethrown() {
        assertThatThrownBy(() -> tracing.traces.continueFrom("boom", TRACEPARENT, () -> {
            throw new IllegalStateException("no");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(tracing.spans.getFinishedSpanItems().getFirst().getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
    }

    @Test
    void withoutTracingNothingIsStoredAndTheWorkStillRuns() {
        Traces disabled = Traces.disabled();
        AtomicReference<Boolean> ran = new AtomicReference<>(false);

        disabled.continueFrom("x", TRACEPARENT, () -> ran.set(true));

        assertThat(disabled.current()).isNull();
        assertThat(ran.get()).isTrue();
    }
}
