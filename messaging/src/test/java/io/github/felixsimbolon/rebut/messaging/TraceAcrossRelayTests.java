package io.github.felixsimbolon.rebut.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob.Kind;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * One trace id from the span that wrote the outbox rows to the consumers on both brokers, through the real relay.
 * Needs Docker: Postgres, Kafka and RabbitMQ.
 */
@Testcontainers
class TraceAcrossRelayTests {

    private static final String TOPIC = "trace.relay.events";
    private static final String QUEUE = "trace.relay.jobs";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

    @Container
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.3.7-management");

    private final TestTracing tracing = new TestTracing();
    private final JsonMapper json = JsonMapper.builder().build();
    private final List<DefaultKafkaProducerFactory<String, String>> producers = new ArrayList<>();

    private JdbcClient jdbc;
    private TransactionTemplate tx;
    private Outbox outbox;
    private CachingConnectionFactory rabbitConnections;
    private OutboxPublisher publisher;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = JdbcClient.create(dataSource);
        tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        outbox = new Outbox(jdbc, json, tracing.traces);
        jdbc.sql("DROP TABLE IF EXISTS outbox").update();
        jdbc.sql("""
                CREATE TABLE outbox (
                    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                    topic        text NOT NULL,
                    message_key  text NOT NULL,
                    payload      jsonb NOT NULL,
                    traceparent  text,
                    destination  text NOT NULL DEFAULT 'KAFKA' CHECK (destination IN ('KAFKA', 'RABBIT')),
                    created_at   timestamptz NOT NULL DEFAULT now(),
                    published_at timestamptz
                )
                """).update();

        rabbitConnections = new CachingConnectionFactory(RABBIT.getHost(), RABBIT.getAmqpPort());
        rabbitConnections.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        rabbitConnections.setPublisherReturns(true);
        var admin = new RabbitAdmin(rabbitConnections);
        admin.deleteQueue(QUEUE);
        admin.declareQueue(new Queue(QUEUE, true));

        var producerFactory = new DefaultKafkaProducerFactory<String, String>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class));
        producers.add(producerFactory);
        publisher = new OutboxPublisher(jdbc, tx, new KafkaTemplate<>(producerFactory),
                new AmqpRabbitSender(rabbitConnections, Duration.ofSeconds(5)), 100, new SimpleMeterRegistry());
    }

    @AfterEach
    void tearDown() {
        producers.forEach(DefaultKafkaProducerFactory::destroy);
        rabbitConnections.destroy();
    }

    @Test
    void oneTraceIdReachesTheKafkaConsumerAndTheRabbitConsumer() {
        NotificationJob message = job();
        Span origin = tracing.tracer.nextSpan().name("POST /orders").start();
        try (Tracer.SpanInScope ignored = tracing.tracer.withSpan(origin)) {
            tx.executeWithoutResult(status -> {
                outbox.add(TOPIC, NotificationJob.class, message);
                outbox.addJob(QUEUE, message);
            });
        } finally {
            origin.end();
        }

        assertThat(publisher.publishAll()).isEqualTo(2);

        ConsumerRecord<String, String> kafkaRecord = firstKafkaRecord(message.orderId().toString());
        AtomicReference<String> seenByKafkaConsumer = new AtomicReference<>();
        tracing.traces.continueFrom(TOPIC + " process", kafkaRecord.headers().lastHeader(Traces.HEADER).value(),
                () -> seenByKafkaConsumer.set(tracing.traces.current()));

        Message rabbitMessage = new RabbitTemplate(rabbitConnections).receive(QUEUE, 5_000);
        assertThat(rabbitMessage).isNotNull();
        AtomicReference<String> seenByRabbitConsumer = new AtomicReference<>();
        tracing.traces.continueFrom(QUEUE + " process", rabbitMessage.getMessageProperties().<String>getHeader(Traces.HEADER),
                () -> seenByRabbitConsumer.set(tracing.traces.current()));

        String traceId = origin.context().traceId();
        assertThat(TestTracing.traceId(seenByKafkaConsumer.get())).isEqualTo(traceId);
        assertThat(TestTracing.traceId(seenByRabbitConsumer.get())).isEqualTo(traceId);
    }

    @Test
    void aRowWrittenWithoutATraceparentIsStillRelayedAndConsumed() {
        UUID orderId = UUID.randomUUID();
        jdbc.sql("INSERT INTO outbox (topic, message_key, payload) VALUES (:topic, :key, '{}'::jsonb)")
                .param("topic", TOPIC).param("key", orderId.toString()).update();
        jdbc.sql("INSERT INTO outbox (topic, message_key, payload, destination) VALUES (:queue, :key, '{}'::jsonb, 'RABBIT')")
                .param("queue", QUEUE).param("key", orderId.toString()).update();

        assertThat(publisher.publishAll()).isEqualTo(2);

        ConsumerRecord<String, String> kafkaRecord = firstKafkaRecord(orderId.toString());
        assertThat(kafkaRecord.headers().lastHeader(Traces.HEADER)).isNull();
        Message rabbitMessage = new RabbitTemplate(rabbitConnections).receive(QUEUE, 5_000);
        assertThat(rabbitMessage).isNotNull();
        assertThat(rabbitMessage.getMessageProperties().getHeaders()).doesNotContainKey(Traces.HEADER);
    }

    private NotificationJob job() {
        return new NotificationJob(UUID.randomUUID(), UUID.randomUUID(), "alice", Kind.CONFIRMED, Instant.now(), null, null, null);
    }

    private ConsumerRecord<String, String> firstKafkaRecord(String key) {
        try (var consumer = new KafkaConsumer<String, String>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "trace-relay-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class))) {
            consumer.subscribe(List.of(TOPIC));
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (key.equals(record.key())) {
                        return record;
                    }
                }
            }
        }
        throw new AssertionError("No Kafka record with key " + key + " arrived within 30 seconds");
    }
}
