package com.cryptotrading.auditit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.auditit.model.Wallet;
import com.cryptotrading.auditit.service.WalletService;
import com.cryptotrading.events.EventClasses;
import com.cryptotrading.events.Topics;
import com.cryptotrading.events.audit.AuditEvent;
import io.apicurio.registry.serde.avro.AvroKafkaDeserializer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * audit_outbox is delivered by the outbox of common-kafka (P6-T02): the record reaches audit.events with the key
 * resourceType:resourceId and the registered schema, and the row is marked SENT.
 */
@SpringBootTest(
        classes = {AuditTestApplication.class, AuditDeliveryIntegrationTest.Topic.class},
        properties = "crypto-trading.outbox.poll-interval=50ms")
@Testcontainers
class AuditDeliveryIntegrationTest {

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

    static final JsonMapper JSON = JsonMapper.builder().build();

    @TestConfiguration(proxyBeanMethods = false)
    static class Topic {

        @Bean
        NewTopic auditEvents() {
            return TopicBuilder.name(Topics.AUDIT_EVENTS).partitions(6).build();
        }
    }

    @DynamicPropertySource
    static void registryUrl(DynamicPropertyRegistry properties) {
        properties.add("apicurio.registry.url", AuditDeliveryIntegrationTest::registryUrl);
    }

    static String registryUrl() {
        return "http://" + APICURIO.getHost() + ":" + APICURIO.getMappedPort(8080) + "/apis/registry/v3";
    }

    /** Registers the schema as scripts/schema-register.sh does (services never register schemas). */
    @BeforeAll
    static void registerSchema() throws IOException, InterruptedException {
        EventClasses.trust();
        // Tests run in libs/common-audit.
        String schema = JSON.readTree(Files.readString(Path.of("../events-schema/src/main/avro/audit/AuditEvent.avsc")))
                .toString();
        ObjectNode body = JSON.createObjectNode();
        body.put("artifactId", Topics.AUDIT_EVENTS + "-value");
        body.put("artifactType", "AVRO");
        ObjectNode content = body.putObject("firstVersion").putObject("content");
        content.put("content", schema);
        content.put("contentType", "application/json");
        HttpResponse<String> response = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(registryUrl()
                                        + "/groups/default/artifacts?ifExists=FIND_OR_CREATE_VERSION&canonical=true"))
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }

    @Autowired
    WalletService wallets;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void auditRecordReachesTheTopic() {
        Wallet wallet = wallets.create("u-1");
        wallets.deposit(wallet.id(), new BigDecimal("50"), "bonus");

        List<ConsumerRecord<String, SpecificRecord>> received = consume(2);

        assertThat(received).allSatisfy(record -> assertThat(record.key()).isEqualTo("WALLET:" + wallet.id()));
        assertThat(received)
                .extracting(record -> ((AuditEvent) record.value()).getAction())
                .containsExactly("WALLET_CREATE", "FUNDS_ALLOCATE");
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(jdbc.queryForObject(
                                "SELECT count(*) FROM audit_outbox WHERE status = 'SENT'", Integer.class))
                        .isEqualTo(2));
    }

    private static List<ConsumerRecord<String, SpecificRecord>> consume(int count) {
        Map<String, Object> config = new HashMap<>();
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        config.put(ConsumerConfig.GROUP_ID_CONFIG, "audit-it-" + UUID.randomUUID());
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        config.put("apicurio.registry.url", registryUrl());
        config.put("apicurio.registry.use-specific-avro-reader", true);
        AvroKafkaDeserializer<SpecificRecord> values = new AvroKafkaDeserializer<>();
        values.configure(config, false);
        List<ConsumerRecord<String, SpecificRecord>> received = new java.util.ArrayList<>();
        try (KafkaConsumer<String, SpecificRecord> consumer =
                new KafkaConsumer<>(config, new StringDeserializer(), values)) {
            consumer.subscribe(List.of(Topics.AUDIT_EVENTS));
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (received.size() < count && System.nanoTime() < deadline) {
                consumer.poll(Duration.ofMillis(200)).forEach(received::add);
            }
        }
        return received;
    }
}
