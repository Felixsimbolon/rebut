package io.github.felixsimbolon.rebut.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob.Kind;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.sql.Types;
import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/** No database: the JDBC statement is a recording stub, so these run without Docker. */
class OutboxTraceparentTests {

    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    private final TestTracing tracing = new TestTracing();
    private final JdbcClient jdbc = mock(JdbcClient.class);
    private final JdbcClient.StatementSpec statement = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
    private final Outbox outbox = new Outbox(jdbc, JsonMapper.builder().build(), tracing.traces);
    private final NotificationJob job = new NotificationJob(UUID.randomUUID(), UUID.randomUUID(), "alice", Kind.CONFIRMED,
            Instant.now(), null, null, null);

    @BeforeEach
    void inATransaction() {
        when(jdbc.sql(anyString())).thenReturn(statement);
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }

    @AfterEach
    void outOfTheTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void aKafkaMessageStoresTheTraceparentOfTheSpanThatWroteIt() {
        Span span = tracing.tracer.nextSpan().name("POST /orders").start();
        try (Tracer.SpanInScope ignored = tracing.tracer.withSpan(span)) {
            outbox.add("some.topic", NotificationJob.class, job);

            String stored = tracing.traces.current();
            verify(statement).param("traceparent", stored, Types.VARCHAR);
            assertThat(TestTracing.traceId(stored)).isEqualTo(span.context().traceId());
        } finally {
            span.end();
        }
    }

    @Test
    void aJobStoresTheTraceparentToo() {
        Span span = tracing.tracer.nextSpan().name("consume").start();
        try (Tracer.SpanInScope ignored = tracing.tracer.withSpan(span)) {
            outbox.addJob("some.queue", job);

            verify(statement).param("traceparent", tracing.traces.current(), Types.VARCHAR);
        } finally {
            span.end();
        }
    }

    @Test
    void withoutASpanTheColumnStaysNull() {
        outbox.add("some.topic", NotificationJob.class, job);

        verify(statement).param("traceparent", null, Types.VARCHAR);
    }

    @Test
    void theRelaySendsTheStoredTraceparentAsAKafkaHeader() {
        ProducerRecord<String, String> record = OutboxPublisher.kafkaRecord("some.topic", "key", "{}", TRACEPARENT);

        Header header = record.headers().lastHeader("traceparent");
        assertThat(new String(header.value())).isEqualTo(TRACEPARENT);
    }

    @Test
    void aRowWithoutATraceparentIsRelayedWithoutTheHeader() {
        ProducerRecord<String, String> record = OutboxPublisher.kafkaRecord("some.topic", "key", "{}", null);

        assertThat(record.headers().lastHeader("traceparent")).isNull();
        assertThat(record.value()).isEqualTo("{}");
    }

    @Test
    void theRabbitMessageCarriesTheTraceparentHeaderOrNone() {
        Message with = AmqpRabbitSender.withTraceparent(TRACEPARENT)
                .postProcessMessage(new Message(new byte[0], new MessageProperties()));
        Message without = AmqpRabbitSender.withTraceparent(null)
                .postProcessMessage(new Message(new byte[0], new MessageProperties()));

        assertThat(with.getMessageProperties().<String>getHeader("traceparent")).isEqualTo(TRACEPARENT);
        assertThat(without.getMessageProperties().getHeaders()).doesNotContainKey("traceparent");
    }
}
