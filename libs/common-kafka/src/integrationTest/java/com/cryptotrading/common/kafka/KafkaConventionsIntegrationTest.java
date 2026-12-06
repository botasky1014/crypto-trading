package com.cryptotrading.common.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.events.marketdata.MarketQuote;
import com.cryptotrading.events.marketdata.MarketTrade;
import com.cryptotrading.events.marketdata.TakerSide;
import io.apicurio.registry.serde.avro.AvroKafkaDeserializer;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

/**
 * common-kafka against the images of Compose {@code mq} (Kafka 4.4.0, Apicurio 3.3.6 with in-memory storage):
 * Avro round trip with exact decimals, the wire format Kafka UI reads, the BACKWARD rule, retry + DLT.
 */
@SpringBootTest
@Testcontainers
class KafkaConventionsIntegrationTest {

    @Container
    @ServiceConnection
    static final KafkaContainer KAFKA =
            new KafkaContainer("apache/kafka:4.4.0").withEnv("KAFKA_HEAP_OPTS", "-Xms256m -Xmx256m");

    @Container
    static final GenericContainer<?> APICURIO = new GenericContainer<>("apicurio/apicurio-registry:3.3.6")
            .withExposedPorts(8080, 9000)
            .withEnv("JAVA_OPTS_APPEND", "-Xms256m -Xmx256m")
            .waitingFor(Wait.forHttp("/health/ready").forPort(9000).withStartupTimeout(Duration.ofMinutes(2)));

    static RegistryClient registry;

    @DynamicPropertySource
    static void registryUrl(DynamicPropertyRegistry properties) {
        properties.add("apicurio.registry.url", KafkaConventionsIntegrationTest::registryUrl);
    }

    static String registryUrl() {
        return "http://" + APICURIO.getHost() + ":" + APICURIO.getMappedPort(8080) + "/apis/registry/v3";
    }

    /**
     * What scripts/schema-register.sh does before any service runs (services never auto-register): the .avsc
     * files of libs/events-schema, compacted like {@code jq -c}.
     */
    @BeforeAll
    static void registerSchemas() throws IOException {
        registry = new RegistryClient(registryUrl());
        for (var topic : Map.of(
                        KafkaTestApplication.TRADES, schemaFile("MarketTrade.avsc"),
                        KafkaTestApplication.QUOTES, schemaFile("MarketQuote.avsc"))
                .entrySet()) {
            assertThat(registry.register(topic.getKey(), topic.getValue(), false)
                            .status())
                    .isEqualTo(200);
            assertThat(registry.backwardRule(topic.getKey()).status()).isEqualTo(204);
        }
    }

    static String schemaFile(String name) throws IOException {
        // Tests run in libs/common-kafka.
        Path file = Path.of("../events-schema/src/main/avro/marketdata", name);
        return RegistryClient.JSON.readTree(Files.readString(file)).toString();
    }

    @Autowired
    KafkaTemplate<String, Object> template;

    @Autowired
    KafkaTestApplication.TradeListener tradeListener;

    @Autowired
    KafkaTestApplication.FailingQuoteListener quoteListener;

    static MarketTrade trade(String price) {
        return MarketTrade.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(Instant.now().truncatedTo(ChronoUnit.MICROS))
                .setProducer("market-data")
                .setSymbol("BTC/USD")
                .setTime(Instant.parse("2026-12-06T12:00:00.123456Z"))
                .setPrice(new BigDecimal(price))
                .setSize(new BigDecimal("0.000000000000000001"))
                .setTradeId(1L)
                .setTakerSide(TakerSide.SELL)
                .build();
    }

    static MarketQuote quote(String symbol) {
        return MarketQuote.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(Instant.now().truncatedTo(ChronoUnit.MICROS))
                .setProducer("market-data")
                .setSymbol(symbol)
                .setTime(Instant.parse("2026-12-06T12:00:00Z"))
                .setBidPrice(new BigDecimal("100.5"))
                .setBidSize(new BigDecimal("1"))
                .setAskPrice(new BigDecimal("100.6"))
                .setAskSize(new BigDecimal("2"))
                .build();
    }

    @Test
    void eventRoundTripKeepsEveryDigitAndTheHeaders() throws Exception {
        MarketTrade sent = trade("98765432109876543210.123456789012345678");
        ProducerRecord<String, Object> record = new ProducerRecord<>(KafkaTestApplication.TRADES, "BTC/USD", sent);
        EventHeaders.setLeaderEpoch(record.headers(), 42);
        EventHeaders.markBackfill(record.headers());

        template.send(record).get(30, TimeUnit.SECONDS);

        ConsumerRecord<String, MarketTrade> received = tradeListener.received.poll(30, TimeUnit.SECONDS);
        assertThat(received).isNotNull();
        MarketTrade trade = received.value();
        assertThat(trade).isEqualTo(sent);
        assertThat(trade.getPrice().toPlainString()).isEqualTo("98765432109876543210.123456789012345678");
        assertThat(trade.getSize()).isEqualByComparingTo("0.000000000000000001");
        assertThat(received.key()).isEqualTo("BTC/USD");
        assertThat(EventHeaders.leaderEpoch(received.headers())).hasValue(42);
        assertThat(EventHeaders.isBackfill(received.headers())).isTrue();
    }

    @Test
    void wireFormatIsTheConfluentOneThatKafkaUiDecodes() throws Exception {
        template.send(KafkaTestApplication.TRADES, "ETH/USD", trade("3000.25")).get(30, TimeUnit.SECONDS);

        ConsumerRecord<byte[], byte[]> raw = readOne(KafkaTestApplication.TRADES, "ETH/USD");
        ByteBuffer value = ByteBuffer.wrap(raw.value());
        // Magic byte 0, then a 4-byte schema id in the body; no Apicurio id headers.
        assertThat(value.get()).isZero();
        int id = value.getInt();
        assertThat(raw.headers().toArray()).extracting(Header::key).noneMatch(key -> key.startsWith("apicurio"));
        RegistryClient.Response schema = registry.confluentSchema(id);
        assertThat(schema.status()).isEqualTo(200);
        assertThat(schema.body()).contains("MarketTrade");
    }

    @Test
    void incompatibleSchemaChangeIsRejected() {
        String current = MarketTrade.getClassSchema().toString();
        // A new required field: readers with the new schema cannot read existing messages.
        String incompatible = current.replace("\"fields\":[", "\"fields\":[{\"name\":\"venue\",\"type\":\"string\"},");
        // The same field with a default is a compatible change.
        String compatible = current.replace(
                "\"fields\":[", "\"fields\":[{\"name\":\"venue\",\"type\":\"string\",\"default\":\"CRYPTO\"},");

        RegistryClient.Response rejected = registry.register(KafkaTestApplication.TRADES, incompatible, true);
        // Apicurio 3 answers a rule violation with 400 (not 409).
        assertThat(rejected.status()).isEqualTo(400);
        assertThat(rejected.body()).contains("RuleViolationException", "Incompatible artifact: md.trades-value");
        assertThat(registry.register(KafkaTestApplication.TRADES, compatible, true)
                        .status())
                .isEqualTo(200);
        // Registering the current schema again finds it instead of adding a version.
        assertThat(registry.register(KafkaTestApplication.TRADES, current, false)
                        .body())
                .contains("\"version\":\"1\"");
    }

    @Test
    void failingListenerIsRetriedThenTheEventGoesToTheDeadLetterTopicWithItsSchema() throws Exception {
        int before = quoteListener.calls.get();
        MarketQuote sent = quote("SOL/USD");

        template.send(KafkaTestApplication.QUOTES, "SOL/USD", sent).get(30, TimeUnit.SECONDS);

        ConsumerRecord<byte[], byte[]> dead = readOne(DeadLetterTopics.of(KafkaTestApplication.QUOTES), "SOL/USD");
        assertThat(quoteListener.calls.get() - before).isEqualTo(3);
        assertThat(header(dead, KafkaHeaders.DLT_EXCEPTION_MESSAGE)).contains("quote rejected: SOL/USD");
        assertThat(header(dead, KafkaHeaders.DLT_ORIGINAL_TOPIC)).isEqualTo(KafkaTestApplication.QUOTES);
        try (AvroKafkaDeserializer<MarketQuote> deserializer = new AvroKafkaDeserializer<>()) {
            deserializer.configure(
                    Map.of(
                            "apicurio.registry.url",
                            registryUrl(),
                            "apicurio.registry.use-specific-avro-reader",
                            "true"),
                    false);
            MarketQuote decoded = deserializer.deserialize(dead.topic(), dead.headers(), dead.value());
            // Amounts come back with scale 18: compare values, not BigDecimal.equals (CLAUDE.md: Decimals.eq).
            assertThat(decoded)
                    .usingRecursiveComparison()
                    .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                    .isEqualTo(sent);
        }
    }

    @Test
    void valueThatCannotBeDeserializedGoesToTheDeadLetterTopicUnchangedWithoutRetry() throws Exception {
        int before = quoteListener.calls.get();
        byte[] garbage = "not avro".getBytes(StandardCharsets.UTF_8);
        try (KafkaProducer<String, byte[]> producer = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class))) {
            producer.send(new ProducerRecord<>(KafkaTestApplication.QUOTES, "POISON", garbage))
                    .get(30, TimeUnit.SECONDS);
        }

        ConsumerRecord<byte[], byte[]> dead = readOne(DeadLetterTopics.of(KafkaTestApplication.QUOTES), "POISON");

        assertThat(dead.value()).isEqualTo(garbage);
        assertThat(header(dead, KafkaHeaders.DLT_EXCEPTION_FQCN)).contains("DeserializationException");
        assertThat(quoteListener.calls.get()).isEqualTo(before);
    }

    private static String header(ConsumerRecord<?, ?> record, String key) {
        Header header = record.headers().lastHeader(key);
        assertThat(header).as(key).isNotNull();
        return new String(header.value(), StandardCharsets.UTF_8);
    }

    /** Reads the topic from the beginning until a record with the key arrives. */
    private static ConsumerRecord<byte[], byte[]> readOne(String topic, String key) {
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
                KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG,
                "it-reader-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG,
                "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG,
                StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,
                ByteArrayDeserializer.class))) {
            consumer.subscribe(List.of(topic));
            List<ConsumerRecord<byte[], byte[]>> found = new ArrayList<>();
            await().atMost(Duration.ofSeconds(30)).until(() -> {
                consumer.poll(Duration.ofMillis(500)).forEach(record -> {
                    if (key.equals(record.key())) {
                        found.add(new ConsumerRecord<>(
                                record.topic(),
                                record.partition(),
                                record.offset(),
                                record.timestamp(),
                                record.timestampType(),
                                record.serializedKeySize(),
                                record.serializedValueSize(),
                                record.key().getBytes(StandardCharsets.UTF_8),
                                record.value(),
                                record.headers(),
                                record.leaderEpoch()));
                    }
                });
                return !found.isEmpty();
            });
            return found.getFirst();
        }
    }
}
