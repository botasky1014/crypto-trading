package com.cryptotrading.outboxit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.common.kafka.EventHeaders;
import com.cryptotrading.common.kafka.RegistryClient;
import com.cryptotrading.common.kafka.outbox.EventOutbox;
import com.cryptotrading.common.kafka.outbox.OutboxDispatcher;
import com.cryptotrading.events.EventClasses;
import com.cryptotrading.events.marketdata.MarketQuote;
import com.cryptotrading.events.marketdata.MarketTrade;
import io.apicurio.registry.serde.avro.AvroKafkaDeserializer;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The outbox end to end (P4-T01) against PostgreSQL, Kafka 4.4.0 (topics are not created automatically, as in
 * Compose) and Apicurio: a rollback sends nothing, a failed delivery is retried and reported as stuck, a crashed
 * dispatcher's messages are delivered by the next one, two instances deliver every message once and in key order,
 * and the trace context travels from the business transaction to the message.
 */
@SpringBootTest(
        classes = OutboxTestApplication.class,
        properties = {
            "spring.application.name=outbox-it",
            "crypto-trading.outbox.poll-interval=50ms",
            "crypto-trading.outbox.batch-size=5",
            "crypto-trading.outbox.send-timeout=2s",
            "crypto-trading.outbox.initial-backoff=200ms",
            "crypto-trading.outbox.max-backoff=1s",
            "crypto-trading.outbox.alert-attempts=2",
            "crypto-trading.outbox.stats-interval=100ms"
        })
@Testcontainers
class OutboxIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

    @Container
    @ServiceConnection
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0")
            .withEnv("KAFKA_HEAP_OPTS", "-Xms256m -Xmx256m")
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");

    @Container
    static final GenericContainer<?> APICURIO = new GenericContainer<>("apicurio/apicurio-registry:3.3.6")
            .withExposedPorts(8080, 9000)
            .withEnv("JAVA_OPTS_APPEND", "-Xms256m -Xmx256m")
            .waitingFor(Wait.forHttp("/health/ready").forPort(9000).withStartupTimeout(Duration.ofMinutes(2)));

    /** Everything that arrives on the two topics, read from the beginning. */
    static final Queue<ConsumerRecord<String, SpecificRecord>> RECEIVED = new ConcurrentLinkedQueue<>();

    static final AtomicBoolean READING = new AtomicBoolean(true);
    static Thread reader;

    @DynamicPropertySource
    static void registryUrl(DynamicPropertyRegistry properties) {
        properties.add("apicurio.registry.url", OutboxIntegrationTest::registryUrl);
    }

    static String registryUrl() {
        return "http://" + APICURIO.getHost() + ":" + APICURIO.getMappedPort(8080) + "/apis/registry/v3";
    }

    @BeforeAll
    static void registerSchemasAndStartReading() throws IOException {
        EventClasses.trust();
        RegistryClient registry = new RegistryClient(registryUrl());
        for (var topic : Map.of(
                        OutboxTestApplication.TRADES, schemaFile("MarketTrade.avsc"),
                        OutboxTestApplication.QUOTES, schemaFile("MarketQuote.avsc"))
                .entrySet()) {
            assertThat(registry.register(topic.getKey(), topic.getValue(), false)
                            .status())
                    .isEqualTo(200);
        }
        reader = Thread.ofPlatform().daemon().name("it-reader").start(OutboxIntegrationTest::read);
    }

    @AfterAll
    static void stopReading() throws InterruptedException {
        READING.set(false);
        reader.join(10_000);
    }

    static String schemaFile(String name) throws IOException {
        // Tests run in libs/common-kafka.
        Path file = Path.of("../events-schema/src/main/avro/marketdata", name);
        return RegistryClient.JSON.readTree(Files.readString(file)).toString();
    }

    private static void read() {
        Map<String, Object> config = new HashMap<>();
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        config.put(ConsumerConfig.GROUP_ID_CONFIG, "it-reader-" + UUID.randomUUID());
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        // The quotes topic appears during the test.
        config.put(ConsumerConfig.METADATA_MAX_AGE_CONFIG, 500);
        config.put("apicurio.registry.url", registryUrl());
        config.put("apicurio.registry.use-specific-avro-reader", true);
        // Instances given to the consumer are not configured by it.
        AvroKafkaDeserializer<SpecificRecord> values = new AvroKafkaDeserializer<>();
        values.configure(config, false);
        try (KafkaConsumer<String, SpecificRecord> consumer =
                new KafkaConsumer<>(config, new StringDeserializer(), values)) {
            consumer.subscribe(Pattern.compile("md\\.(trades|quotes)"));
            while (READING.get()) {
                consumer.poll(Duration.ofMillis(200)).forEach(RECEIVED::add);
            }
        }
    }

    @Autowired
    EventOutbox outbox;

    @Autowired
    OutboxDispatcher dispatcher;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DataSource dataSource;

    @Autowired
    MeterRegistry meters;

    @Autowired
    Tracer tracer;

    @Autowired
    InMemorySpanExporter spans;

    private TransactionTemplate tx() {
        return new TransactionTemplate(transactionManager);
    }

    static MarketTrade trade(String key, long sequence) {
        return MarketTrade.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(Instant.now().truncatedTo(ChronoUnit.MICROS))
                .setProducer("outbox-it")
                .setSymbol(key)
                .setTime(Instant.parse("2026-12-07T00:00:00Z"))
                .setPrice(new BigDecimal("98765.4321"))
                .setSize(new BigDecimal("0.000000000000000001"))
                .setTradeId(sequence)
                .setTakerSide(null)
                .build();
    }

    static MarketQuote quote(String key) {
        return MarketQuote.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(Instant.now().truncatedTo(ChronoUnit.MICROS))
                .setProducer("outbox-it")
                .setSymbol(key)
                .setTime(Instant.parse("2026-12-07T00:00:00Z"))
                .setBidPrice(new BigDecimal("1"))
                .setBidSize(new BigDecimal("1"))
                .setAskPrice(new BigDecimal("2"))
                .setAskSize(new BigDecimal("1"))
                .build();
    }

    private static List<ConsumerRecord<String, SpecificRecord>> received(String key) {
        return RECEIVED.stream().filter(r -> key.equals(r.key())).toList();
    }

    private static List<Long> sequences(String key) {
        return received(key).stream()
                .map(r -> ((MarketTrade) r.value()).getTradeId())
                .toList();
    }

    private static String header(ConsumerRecord<?, ?> record, String name) {
        Header header = record.headers().lastHeader(name);
        assertThat(header).as(name).isNotNull();
        return new String(header.value(), StandardCharsets.UTF_8);
    }

    private double counter(MeterRegistry registry, String name, String topic) {
        Counter counter = registry.find(name).tag("topic", topic).counter();
        return counter == null ? 0 : counter.count();
    }

    private double gauge(String name) {
        Gauge gauge = meters.find(name).gauge();
        return gauge == null ? -1 : gauge.value();
    }

    @Test
    void rolledBackEventIsNeverSentAndCommittedOneArrivesWithItsHeaders() {
        tx().executeWithoutResult(status -> {
            outbox.publish(OutboxTestApplication.TRADES, "rolled-back", trade("rolled-back", 1));
            status.setRollbackOnly(); // the business change failed
        });
        MarketTrade committed = trade("committed", 1);
        tx().executeWithoutResult(status -> outbox.publish(
                OutboxTestApplication.TRADES, "committed", committed, Map.of(EventHeaders.BACKFILL, "true")));

        await().atMost(Duration.ofSeconds(30))
                .until(() -> !received("committed").isEmpty());

        ConsumerRecord<String, SpecificRecord> record = received("committed").getFirst();
        assertThat(record.value())
                .usingRecursiveComparison()
                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .isEqualTo(committed);
        assertThat(EventHeaders.isBackfill(record.headers())).isTrue();
        assertThat(received("rolled-back")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE msg_key = 'rolled-back'", Long.class))
                .isZero();
        // Marked after the send, in the dispatcher's transaction.
        await().atMost(Duration.ofSeconds(10))
                .until(() -> "SENT"
                        .equals(jdbc.queryForObject(
                                "SELECT status FROM outbox WHERE msg_key = 'committed'", String.class)));
    }

    @Test
    void publishingOutsideATransactionIsRefused() {
        assertThatThrownBy(() -> outbox.publish(OutboxTestApplication.TRADES, "no-tx", trade("no-tx", 1)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void traceContextOfTheBusinessTransactionIsTheParentOfTheDelivery() {
        Span business = tracer.nextSpan().name("business").start();
        try (Tracer.SpanInScope scope = tracer.withSpan(business)) {
            tx().executeWithoutResult(
                            status -> outbox.publish(OutboxTestApplication.TRADES, "traced", trade("traced", 1)));
        } finally {
            business.end();
        }
        String traceId = business.context().traceId();

        await().atMost(Duration.ofSeconds(30)).until(() -> !received("traced").isEmpty());

        assertThat(header(received("traced").getFirst(), EventHeaders.TRACEPARENT))
                .startsWith("00-" + traceId + "-");
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(spans.getFinishedSpanItems())
                        .filteredOn(span -> span.getName().equals("outbox send"))
                        .extracting(SpanData::getTraceId, SpanData::getParentSpanId)
                        .contains(tuple(traceId, business.context().spanId())));
    }

    @Test
    void failedDeliveryIsRetriedReportedAsStuckAndDeliveredOnceTheTopicExists() throws Exception {
        double failedBefore = counter(meters, "outbox.send.failed", OutboxTestApplication.QUOTES);
        tx().executeWithoutResult(status -> outbox.publish(OutboxTestApplication.QUOTES, "retry", quote("retry")));

        // The topic does not exist: every attempt fails and the message stays pending with a growing count.
        await().atMost(Duration.ofSeconds(30))
                .until(() ->
                        jdbc.queryForObject("SELECT attempts FROM outbox WHERE msg_key = 'retry'", Integer.class) >= 2);
        assertThat(jdbc.queryForObject("SELECT status FROM outbox WHERE msg_key = 'retry'", String.class))
                .isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT last_error FROM outbox WHERE msg_key = 'retry'", String.class))
                .contains("UnknownTopicOrPartitionException");
        assertThat(counter(meters, "outbox.send.failed", OutboxTestApplication.QUOTES) - failedBefore)
                .isGreaterThanOrEqualTo(2);
        await().atMost(Duration.ofSeconds(10)).until(() -> gauge("outbox.stuck.current") == 1);

        try (Admin admin =
                Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(OutboxTestApplication.QUOTES, 6, (short) 1)))
                    .all()
                    .get(30, TimeUnit.SECONDS);
        }

        await().atMost(Duration.ofSeconds(60)).until(() -> !received("retry").isEmpty());
        assertThat(received("retry")).hasSize(1);
        await().atMost(Duration.ofSeconds(10))
                .until(() -> "SENT"
                        .equals(jdbc.queryForObject(
                                "SELECT status FROM outbox WHERE msg_key = 'retry'", String.class)));
        await().atMost(Duration.ofSeconds(10)).until(() -> gauge("outbox.stuck.current") == 0);
    }

    @Test
    void messagesOfACrashedDispatcherAreDeliveredByTheNextOne() throws Exception {
        dispatcher.stop();
        try (Connection crashed = dataSource.getConnection()) {
            tx().executeWithoutResult(
                            status -> outbox.publish(OutboxTestApplication.TRADES, "crash", trade("crash", 1)));
            tx().executeWithoutResult(
                            status -> outbox.publish(OutboxTestApplication.TRADES, "crash", trade("crash", 2)));

            // A dispatcher locked the first message and died before committing.
            crashed.setAutoCommit(false);
            try (Statement statement = crashed.createStatement();
                    ResultSet locked = statement.executeQuery(
                            "SELECT id FROM outbox WHERE msg_key = 'crash' ORDER BY id LIMIT 1 FOR UPDATE")) {
                assertThat(locked.next()).isTrue();
            }
            dispatcher.start();

            // While the lock is held, neither message goes out: the second one waits for the first.
            await().during(Duration.ofSeconds(1))
                    .atMost(Duration.ofSeconds(3))
                    .until(() -> received("crash").isEmpty());

            crashed.rollback(); // the crashed instance's transaction ends
        } finally {
            dispatcher.start();
        }

        await().atMost(Duration.ofSeconds(30)).until(() -> received("crash").size() == 2);
        assertThat(sequences("crash")).containsExactly(1L, 2L);
    }

    @Test
    void twoInstancesDeliverEveryMessageOnceInKeyOrder() {
        int keys = 20;
        int perKey = 30;
        double sentBefore = counter(meters, "outbox.sent", OutboxTestApplication.TRADES);
        try (ConfigurableApplicationContext second = new SpringApplicationBuilder(OutboxTestApplication.class)
                .properties(secondInstance())
                .run()) {
            MeterRegistry secondMeters = second.getBean(MeterRegistry.class);

            // Committed at once, so both instances find work.
            tx().executeWithoutResult(status -> {
                for (int sequence = 1; sequence <= perKey; sequence++) {
                    for (int key = 0; key < keys; key++) {
                        outbox.publish(OutboxTestApplication.TRADES, "pair-" + key, trade("pair-" + key, sequence));
                    }
                }
            });

            await().atMost(Duration.ofSeconds(90))
                    .until(() -> RECEIVED.stream()
                                    .filter(r -> r.key().startsWith("pair-"))
                                    .count()
                            >= (long) keys * perKey);
            // Nothing more arrives: no message was sent twice.
            await().during(Duration.ofSeconds(2))
                    .atMost(Duration.ofSeconds(5))
                    .until(() -> RECEIVED.stream()
                                    .filter(r -> r.key().startsWith("pair-"))
                                    .count()
                            == (long) keys * perKey);

            List<Long> expected = new ArrayList<>();
            for (long sequence = 1; sequence <= perKey; sequence++) {
                expected.add(sequence);
            }
            for (int key = 0; key < keys; key++) {
                assertThat(sequences("pair-" + key)).as("pair-" + key).isEqualTo(expected);
            }
            double first = counter(meters, "outbox.sent", OutboxTestApplication.TRADES) - sentBefore;
            double other = counter(secondMeters, "outbox.sent", OutboxTestApplication.TRADES);
            assertThat(first + other).isEqualTo(keys * perKey);
            assertThat(first).as("sent by the first instance").isPositive();
            assertThat(other).as("sent by the second instance").isPositive();
        }
    }

    private static Map<String, Object> secondInstance() {
        Map<String, Object> properties = new HashMap<>();
        properties.put("spring.application.name", "outbox-it-2");
        properties.put("spring.datasource.url", POSTGRES.getJdbcUrl());
        properties.put("spring.datasource.username", POSTGRES.getUsername());
        properties.put("spring.datasource.password", POSTGRES.getPassword());
        properties.put("spring.kafka.bootstrap-servers", KAFKA.getBootstrapServers());
        properties.put("apicurio.registry.url", registryUrl());
        properties.put("crypto-trading.outbox.poll-interval", "50ms");
        properties.put("crypto-trading.outbox.batch-size", "5");
        properties.put("crypto-trading.outbox.send-timeout", "2s");
        return properties;
    }
}
