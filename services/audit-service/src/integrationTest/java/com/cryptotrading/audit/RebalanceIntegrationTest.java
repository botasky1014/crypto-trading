package com.cryptotrading.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.audit.model.dto.ChainCheckResult;
import com.cryptotrading.audit.service.ChainCheckService;
import com.cryptotrading.events.EventClasses;
import com.cryptotrading.events.Topics;
import com.cryptotrading.events.audit.AuditEvent;
import io.apicurio.registry.serde.avro.AvroKafkaSerializer;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Key scenario 9, scaling out: events keep arriving on all 6 partitions while a second audit-service instance joins
 * the consumer group and then the first one leaves (two rebalances). Every event is stored once, every chain has
 * consecutive sequence numbers without conflicts, and the check passes.
 */
@Testcontainers
class RebalanceIntegrationTest {

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0")
            .withEnv("KAFKA_HEAP_OPTS", "-Xms256m -Xmx256m")
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false")
            .withEnv("KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS", "0");

    @Container
    static final GenericContainer<?> APICURIO = new GenericContainer<>("apicurio/apicurio-registry:3.3.6")
            .withExposedPorts(8080, 9000)
            .withEnv("JAVA_OPTS_APPEND", "-Xms256m -Xmx256m")
            .waitingFor(Wait.forHttp("/health/ready").forPort(9000).withStartupTimeout(Duration.ofMinutes(2)));

    static final int EVENTS = 600;

    /**
     * The sender stops halfway until the second instance has partitions. Without the pause a slow runner (CI) may
     * send and store every event while the second instance is still starting, which then stores nothing.
     */
    static final CountDownLatch SECOND_ASSIGNED = new CountDownLatch(1);

    final List<ConfigurableApplicationContext> instances = new ArrayList<>();

    @BeforeAll
    static void topicAndSchema() throws Exception {
        EventClasses.trust();
        try (Admin admin =
                Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(
                            new NewTopic(Topics.AUDIT_EVENTS, 6, (short) 1),
                            new NewTopic(Topics.AUDIT_EVENTS + ".DLT", 6, (short) 1)))
                    .all()
                    .get();
        }
        registerSchema();
    }

    @AfterEach
    void stopInstances() {
        instances.forEach(ConfigurableApplicationContext::close);
    }

    @Test
    void chainsDoNotForkWhileInstancesComeAndGo() throws Exception {
        AuditDatabase.truncate();
        ConfigurableApplicationContext first = start();

        CompletableFuture<Void> sending = CompletableFuture.runAsync(RebalanceIntegrationTest::send);
        awaitStored(EVENTS / 4);
        ConfigurableApplicationContext second = start();
        awaitAssigned(second);
        SECOND_ASSIGNED.countDown();
        // The first instance leaves only once the second one has stored records while events keep arriving.
        await().atMost(Duration.ofSeconds(90))
                .pollInterval(Duration.ofMillis(200))
                .until(() -> stored(second) > 0);
        double storedByFirst = stored(first);
        first.close();
        sending.get();
        awaitStored(EVENTS);

        JdbcTemplate db = AuditDatabase.superuser();
        assertThat(db.queryForObject("SELECT count(DISTINCT event_id) FROM audit_log", Long.class))
                .isEqualTo(EVENTS);
        assertThat(db.queryForObject("SELECT count(*) FROM audit_chain_seq", Long.class))
                .isEqualTo(EVENTS);
        // Per chain: seq 1..n without gaps, the head at n.
        assertThat(db.queryForList("""
                        SELECT h.partition FROM audit_chain_head h
                        JOIN (SELECT partition, count(*) AS n, max(seq) AS top FROM audit_log GROUP BY partition) l
                          ON l.partition = h.partition
                        WHERE l.n <> l.top OR h.last_seq <> l.top
                        """, Integer.class)).isEmpty();
        assertThat(db.queryForObject("SELECT count(*) FROM audit_chain_head", Long.class))
                .isEqualTo(6);
        // Both instances stored records.
        assertThat(storedByFirst).isPositive();
        assertThat(stored(second)).isPositive();

        List<ChainCheckResult> results = second.getBean(ChainCheckService.class).checkAll();
        assertThat(results)
                .hasSize(6)
                .allSatisfy(result -> assertThat(result.ok())
                        .as("partition " + result.partition())
                        .isTrue());
        assertThat(results.stream().mapToLong(ChainCheckResult::recordsChecked).sum())
                .isEqualTo(EVENTS);
    }

    private ConfigurableApplicationContext start() {
        Map<String, Object> properties = new HashMap<>(AuditDatabase.properties());
        properties.put("server.port", "0");
        properties.put("spring.kafka.bootstrap-servers", KAFKA.getBootstrapServers());
        properties.put("apicurio.registry.url", registryUrl());
        properties.put("audit.chain-check.cron", "-");
        properties.put("audit.partitions.cron", "-");
        String[] args = properties.entrySet().stream()
                .map(entry -> "--" + entry.getKey() + "=" + entry.getValue())
                .toArray(String[]::new);
        ConfigurableApplicationContext context = new SpringApplicationBuilder(AuditServiceApplication.class).run(args);
        instances.add(context);
        return context;
    }

    /** Spread over the partitions (key = resource), a few milliseconds apart so the rebalances happen meanwhile. */
    private static void send() {
        Map<String, Object> config = new HashMap<>();
        config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        config.put(ProducerConfig.ACKS_CONFIG, "all");
        config.put("apicurio.registry.url", registryUrl());
        config.put("apicurio.registry.auto-register", "false");
        config.put("apicurio.registry.http.adapter", "JDK");
        AvroKafkaSerializer<AuditEvent> values = new AvroKafkaSerializer<>();
        values.configure(config, false);
        try (KafkaProducer<String, AuditEvent> producer = new KafkaProducer<>(config, new StringSerializer(), values)) {
            for (int i = 0; i < EVENTS; i++) {
                AuditEvent event = AuditEvents.event("u-" + (i % 7))
                        .setResourceId(Integer.toString(i))
                        .build();
                var _ = producer.send(new ProducerRecord<>(Topics.AUDIT_EVENTS, "ORDER:" + i, event));
                if (i == EVENTS / 2) {
                    SECOND_ASSIGNED.await();
                }
                Thread.sleep(10);
            }
            producer.flush();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void awaitAssigned(ConfigurableApplicationContext instance) {
        KafkaListenerEndpointRegistry registry = instance.getBean(KafkaListenerEndpointRegistry.class);
        await().atMost(Duration.ofSeconds(90))
                .pollInterval(Duration.ofMillis(200))
                .until(() -> registry.getListenerContainers().stream()
                        .map(MessageListenerContainer::getAssignedPartitions)
                        .anyMatch(partitions -> partitions != null && !partitions.isEmpty()));
    }

    private static void awaitStored(int records) {
        JdbcTemplate db = AuditDatabase.superuser();
        await().atMost(Duration.ofSeconds(90))
                .pollInterval(Duration.ofMillis(200))
                .untilAsserted(() -> assertThat(db.queryForObject("SELECT count(*) FROM audit_log", Long.class))
                        .isGreaterThanOrEqualTo(records));
    }

    private static double stored(ConfigurableApplicationContext instance) {
        return instance.getBean(MeterRegistry.class).find("audit.events").counters().stream()
                .mapToDouble(counter -> counter.count())
                .sum();
    }

    static String registryUrl() {
        return "http://" + APICURIO.getHost() + ":" + APICURIO.getMappedPort(8080) + "/apis/registry/v3";
    }

    /** As scripts/schema-register.sh (services never register schemas). Tests run in services/audit-service. */
    private static void registerSchema() throws IOException, InterruptedException {
        JsonMapper json = JsonMapper.builder().build();
        String schema = json.readTree(
                        Files.readString(Path.of("../../libs/events-schema/src/main/avro/audit/AuditEvent.avsc")))
                .toString();
        ObjectNode body = json.createObjectNode();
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
}
