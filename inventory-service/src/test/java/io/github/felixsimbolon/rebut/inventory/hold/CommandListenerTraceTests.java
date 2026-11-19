package io.github.felixsimbolon.rebut.inventory.hold;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand;
import io.github.felixsimbolon.rebut.contracts.inventory.InventoryCommand.ReleaseHold;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository;
import io.github.felixsimbolon.rebut.messaging.Inbox;
import io.github.felixsimbolon.rebut.messaging.Outbox;
import io.github.felixsimbolon.rebut.messaging.TestTracing;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** No Docker: the hold logic and the inbox are stubs, only the trace around the call is looked at. */
class CommandListenerTraceTests {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final byte[] TRACEPARENT = ("00-" + TRACE_ID + "-00f067aa0ba902b7-01").getBytes(StandardCharsets.UTF_8);

    private final TestTracing tracing = new TestTracing();
    private final JsonMapper json = JsonMapper.builder().build();
    private final Inbox inbox = mock(Inbox.class);
    private final Holds holds = mock(Holds.class);
    private final InventoryCommandListener listener = new InventoryCommandListener(json,
            new TransactionTemplate(mock(PlatformTransactionManager.class)), inbox, mock(Outbox.class), holds,
            mock(CatalogRepository.class), tracing.traces);
    private final AtomicReference<String> traceparentSeen = new AtomicReference<>();

    private String releaseCommand() {
        return json.writerFor(InventoryCommand.class).writeValueAsString(new ReleaseHold(UUID.randomUUID(), UUID.randomUUID()));
    }

    private void recordTheTraceOfRelease() {
        when(inbox.firstTime(any())).thenReturn(true);
        doAnswer(call -> {
            traceparentSeen.set(tracing.traces.current());
            return null;
        }).when(holds).release(any());
    }

    @Test
    void aCommandIsHandledInTheTraceOfTheHeader() {
        recordTheTraceOfRelease();

        listener.on(releaseCommand(), TRACEPARENT);

        assertThat(TestTracing.traceId(traceparentSeen.get())).isEqualTo(TRACE_ID);
    }

    @Test
    void aCommandWithoutAHeaderIsStillHandled() {
        recordTheTraceOfRelease();

        listener.on(releaseCommand(), null);

        assertThat(traceparentSeen.get()).isNotNull();
        assertThat(TestTracing.traceId(traceparentSeen.get())).isNotEqualTo(TRACE_ID);
    }
}
