package io.github.felixsimbolon.rebut.payment.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.ChargePayment;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.RefundPayment;
import io.github.felixsimbolon.rebut.messaging.TestTracing;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** No Docker: the services are stubs, only the trace around the call is looked at. */
class CommandListenerTraceTests {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final byte[] TRACEPARENT = ("00-" + TRACE_ID + "-00f067aa0ba902b7-01").getBytes(StandardCharsets.UTF_8);

    private final TestTracing tracing = new TestTracing();
    private final JsonMapper json = JsonMapper.builder().build();
    private final ChargeService charges = mock(ChargeService.class);
    private final RefundService refunds = mock(RefundService.class);
    private final PaymentCommandListener listener = new PaymentCommandListener(json, charges, refunds, tracing.traces);
    private final AtomicReference<String> traceparentSeen = new AtomicReference<>();

    @Test
    void aChargeIsHandledInTheTraceOfTheHeader() {
        doAnswer(call -> {
            traceparentSeen.set(tracing.traces.current());
            return null;
        }).when(charges).charge(any());

        listener.on(json.writerFor(PaymentCommand.class).writeValueAsString(
                new ChargePayment(UUID.randomUUID(), UUID.randomUUID(), 1000, "tok_ok", Instant.now())), TRACEPARENT);

        assertThat(TestTracing.traceId(traceparentSeen.get())).isEqualTo(TRACE_ID);
    }

    @Test
    void aRefundWithoutAHeaderIsStillHandled() {
        doAnswer(call -> {
            traceparentSeen.set(tracing.traces.current());
            return null;
        }).when(refunds).refund(any());

        listener.on(json.writerFor(PaymentCommand.class).writeValueAsString(
                new RefundPayment(UUID.randomUUID(), UUID.randomUUID())), null);

        assertThat(traceparentSeen.get()).isNotNull();
        assertThat(TestTracing.traceId(traceparentSeen.get())).isNotEqualTo(TRACE_ID);
    }
}
