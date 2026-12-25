package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.HoldConfirmed;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.github.felixsimbolon.rebut.contracts.payment.Purpose;
import io.github.felixsimbolon.rebut.messaging.Inbox;
import io.github.felixsimbolon.rebut.messaging.TestTracing;
import io.github.felixsimbolon.rebut.order.resale.ResaleFlow;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** No Docker: the flow and the inbox are stubs, only the trace around the call is looked at. */
class EventListenerTraceTests {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-00f067aa0ba902b7-01";

    private final TestTracing tracing = new TestTracing();
    private final JsonMapper json = JsonMapper.builder().build();
    private final PurchaseFlow flow = mock(PurchaseFlow.class);
    private final ResaleFlow resales = mock(ResaleFlow.class);
    private final Inbox inbox = mock(Inbox.class);
    private final EventListener listener = new EventListener(flow, resales, inbox,
            new TransactionTemplate(mock(PlatformTransactionManager.class)), json, tracing.traces);
    private final AtomicReference<String> traceparentSeen = new AtomicReference<>();

    @Test
    void anInventoryEventIsHandledInTheTraceOfTheHeader() {
        when(inbox.firstTime(any())).thenReturn(true);
        doAnswer(call -> {
            traceparentSeen.set(tracing.traces.current());
            return null;
        }).when(flow).on(any(InventoryEvent.class));

        listener.onInventoryEvent(json.writerFor(InventoryEvent.class).writeValueAsString(
                new HoldConfirmed(UUID.randomUUID(), UUID.randomUUID())), TRACEPARENT);

        assertThat(TestTracing.traceId(traceparentSeen.get())).isEqualTo(TRACE_ID);
    }

    @Test
    void aPaymentEventWithoutAHeaderIsStillHandled() {
        when(inbox.firstTime(any())).thenReturn(true);
        doAnswer(call -> {
            traceparentSeen.set(tracing.traces.current());
            return null;
        }).when(flow).on(any(PaymentEvent.class));

        listener.onPaymentEvent(json.writerFor(PaymentEvent.class).writeValueAsString(
                new PaymentSucceeded(UUID.randomUUID(), UUID.randomUUID())), null);

        assertThat(traceparentSeen.get()).isNotNull();
        assertThat(TestTracing.traceId(traceparentSeen.get())).isNotEqualTo(TRACE_ID);
    }

    @Test
    void thePaymentOfAResaleGoesToTheResaleFlow() {
        when(inbox.firstTime(any())).thenReturn(true);
        PaymentSucceeded paid = new PaymentSucceeded(UUID.randomUUID(), UUID.randomUUID(), Purpose.RESALE);

        listener.onPaymentEvent(json.writerFor(PaymentEvent.class).writeValueAsString(paid), null);

        verify(resales).on(paid);
        verifyNoInteractions(flow);
    }
}
