package io.github.felixsimbolon.rebut.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob.Kind;
import io.github.felixsimbolon.rebut.messaging.TestTracing;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** No Docker: the notifications are a stub, only the trace around the call is looked at. */
class JobListenerTraceTests {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-00f067aa0ba902b7-01";

    private final TestTracing tracing = new TestTracing();
    private final JsonMapper json = JsonMapper.builder().build();
    private final Notifications notifications = mock(Notifications.class);
    private final JobListener listener = new JobListener(notifications, json, tracing.traces);
    private final AtomicReference<String> traceparentSeenBySend = new AtomicReference<>();
    private final String body = json.writeValueAsString(
            new NotificationJob(UUID.randomUUID(), UUID.randomUUID(), "alice", Kind.CONFIRMED, Instant.now(), null, null, null));

    private void recordTheTraceOfSend() {
        doAnswer(call -> {
            traceparentSeenBySend.set(tracing.traces.current());
            return true;
        }).when(notifications).send(any());
    }

    @Test
    void aJobWithATraceparentIsHandledInThatTrace() {
        recordTheTraceOfSend();

        listener.on(body, TRACEPARENT);

        assertThat(TestTracing.traceId(traceparentSeenBySend.get())).isEqualTo(TRACE_ID);
        assertThat(tracing.spans.getFinishedSpanItems()).singleElement()
                .satisfies(span -> assertThat(span.getTraceId()).isEqualTo(TRACE_ID));
    }

    @Test
    void aJobFromBeforeTracesWereStoredIsStillHandled() {
        recordTheTraceOfSend();

        listener.on(body, null);

        assertThat(traceparentSeenBySend.get()).isNotNull();
        assertThat(TestTracing.traceId(traceparentSeenBySend.get())).isNotEqualTo(TRACE_ID);
    }
}
