package io.github.felixsimbolon.rebut.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob.Kind;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
class RabbitOutboxTests {

    private static final String QUEUE = "outbox.test.jobs";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");

    @Container
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.3.7-management");

    private final JsonMapper json = JsonMapper.builder().build();
    private final KafkaTemplate<String, String> kafka = kafkaThatAcknowledges();

    private JdbcClient jdbc;
    private TransactionTemplate tx;
    private Outbox outbox;
    private CachingConnectionFactory connections;
    private final List<CachingConnectionFactory> opened = new ArrayList<>();

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = JdbcClient.create(dataSource);
        tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        outbox = new Outbox(jdbc, json);
        createOutboxTable("destination text NOT NULL DEFAULT 'KAFKA' CHECK (destination IN ('KAFKA', 'RABBIT')),");

        connections = connectionTo(RABBIT.getHost(), RABBIT.getAmqpPort());
        var admin = new RabbitAdmin(connections);
        admin.deleteQueue(QUEUE);
        admin.declareQueue(new Queue(QUEUE, true));
    }

    @AfterEach
    void tearDown() {
        opened.forEach(CachingConnectionFactory::destroy);
    }

    @Test
    void aJobIsMarkedSentOnlyAfterTheBrokerConfirmsAndIsThenOnTheQueue() {
        UUID order = addJob(QUEUE, Kind.CONFIRMED);

        int sent = publisher(connections).publishRabbitBatch();

        assertThat(sent).isEqualTo(1);
        assertThat(publishedAt(order)).isPresent();
        var received = new RabbitTemplate(connections).receive(QUEUE, 5_000);
        assertThat(received).isNotNull();
        assertThat(new String(received.getBody())).contains(order.toString(), "\"kind\": \"CONFIRMED\"");
    }

    @Test
    void aJobStaysUnsentWhenTheBrokerIsUnreachable() throws IOException {
        UUID order = addJob(QUEUE, Kind.CONFIRMED);
        var unreachable = connectionTo("localhost", closedPort());

        assertThatThrownBy(() -> publisher(unreachable).publishRabbitBatch()).isInstanceOf(RuntimeException.class);

        assertThat(publishedAt(order)).isEmpty();
    }

    @Test
    void aJobStaysUnsentWhenNoQueueTakesIt() {
        UUID order = addJob("outbox.test.missing", Kind.EXPIRED);

        assertThatThrownBy(() -> publisher(connections).publishRabbitBatch())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("outbox.test.missing");

        assertThat(publishedAt(order)).isEmpty();
    }

    @Test
    void aSentJobIsNotSentAgain() {
        addJob(QUEUE, Kind.REFUNDED);
        var publisher = publisher(connections);

        assertThat(publisher.publishRabbitBatch()).isEqualTo(1);
        assertThat(publisher.publishRabbitBatch()).isZero();
    }

    @Test
    void kafkaRowsGoToKafkaAndRabbitRowsToRabbit() {
        UUID job = addJob(QUEUE, Kind.CONFIRMED);
        UUID event = UUID.randomUUID();
        addKafkaMessage(event);

        int sent = publisher(connections).publishAll();

        assertThat(sent).isEqualTo(2);
        verify(kafka).send(argThat((ProducerRecord<String, String> record) -> record.topic().equals("some.topic")
                && event.toString().equals(record.key()) && "{}".equals(record.value())));
        verify(kafka, never()).send(argThat((ProducerRecord<String, String> record) -> job.toString().equals(record.key())));
        assertThat(publishedAt(job)).isPresent();
        assertThat(publishedAt(event)).isPresent();
    }

    @Test
    void aBrokenRabbitDoesNotStopKafkaRowsAndTheFailureIsStillReported() throws IOException {
        UUID job = addJob(QUEUE, Kind.CONFIRMED);
        UUID event = UUID.randomUUID();
        addKafkaMessage(event);
        var publisher = publisher(connectionTo("localhost", closedPort()));

        assertThatThrownBy(publisher::publishAll).isInstanceOf(RuntimeException.class);

        assertThat(publishedAt(event)).isPresent();
        assertThat(publishedAt(job)).isEmpty();
    }

    @Test
    void aServiceWithoutRabbitPublishesKafkaRowsFromATableWithoutTheDestinationColumn() {
        createOutboxTable("");
        UUID event = UUID.randomUUID();
        jdbc.sql("INSERT INTO outbox (topic, message_key, payload) VALUES ('some.topic', :key, '{}'::jsonb)")
                .param("key", event.toString()).update();
        var publisher = new OutboxPublisher(jdbc, tx, kafka, 100, new SimpleMeterRegistry());

        assertThat(publisher.publishAll()).isEqualTo(1);
        assertThat(publishedAt(event)).isPresent();
    }

    private OutboxPublisher publisher(CachingConnectionFactory factory) {
        return new OutboxPublisher(jdbc, tx, kafka, new AmqpRabbitSender(factory, Duration.ofSeconds(5)), 100,
                new SimpleMeterRegistry());
    }

    private CachingConnectionFactory connectionTo(String host, int port) {
        var factory = new CachingConnectionFactory(host, port);
        factory.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        factory.setPublisherReturns(true);
        factory.setConnectionTimeout(1_000);
        opened.add(factory);
        return factory;
    }

    private UUID addJob(String queue, Kind kind) {
        UUID order = UUID.randomUUID();
        tx.executeWithoutResult(status -> outbox.addJob(queue,
                new NotificationJob(UUID.randomUUID(), order, "alice", kind, Instant.now(), null, null, null)));
        return order;
    }

    private void addKafkaMessage(UUID key) {
        jdbc.sql("INSERT INTO outbox (topic, message_key, payload) VALUES ('some.topic', :key, '{}'::jsonb)")
                .param("key", key.toString()).update();
    }

    private Optional<Object> publishedAt(UUID key) {
        return jdbc.sql("SELECT published_at FROM outbox WHERE message_key = :key")
                .param("key", key.toString()).query((rs, n) -> Optional.ofNullable(rs.getObject("published_at"))).single();
    }

    private void createOutboxTable(String destinationColumn) {
        jdbc.sql("DROP TABLE IF EXISTS outbox").update();
        jdbc.sql("""
                CREATE TABLE outbox (
                    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                    topic        text NOT NULL,
                    message_key  text NOT NULL,
                    payload      jsonb NOT NULL,
                    traceparent  text,
                    %s
                    created_at   timestamptz NOT NULL DEFAULT now(),
                    published_at timestamptz
                )
                """.formatted(destinationColumn)).update();
    }

    @SuppressWarnings("unchecked")
    private static KafkaTemplate<String, String> kafkaThatAcknowledges() {
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        doReturn(CompletableFuture.completedFuture(null)).when(kafka).send(any(ProducerRecord.class));
        return kafka;
    }

    private static int closedPort() throws IOException {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
