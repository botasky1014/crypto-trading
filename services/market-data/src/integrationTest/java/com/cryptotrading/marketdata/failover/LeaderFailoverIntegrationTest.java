package com.cryptotrading.marketdata.failover;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.common.kafka.EventHeaders;
import com.cryptotrading.events.EventClasses;
import com.cryptotrading.events.Topics;
import com.cryptotrading.events.marketdata.Bar;
import com.redis.testcontainers.RedisContainer;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Properties;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Key scenario 3, market data part (design.md 13, 5.2.2; P3-T11): two market-data instances and alpaca-mock run as
 * separate processes against PostgreSQL, Redis, Kafka and Apicurio. The leader is killed (kill -9: its lock stays
 * until the TTL ends) just before a minute bar is due, so that bar never reaches the old leader's stream. Expected:
 * the other instance becomes leader within 30 seconds, with a higher epoch, and its backfill sends the missed bar,
 * so {@code md.bars.1m} has every bar alpaca-mock has for the whole time, without gaps.
 *
 * <p>Takes about four minutes: bars come once a minute, in real time.
 */
@Testcontainers
class LeaderFailoverIntegrationTest {

    static final List<String> SYMBOLS = List.of("BTC/USD", "ETH/USD");
    static final Duration TAKEOVER_LIMIT = Duration.ofSeconds(30);
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final Pattern LEADER_ACTIVE =
            Pattern.compile("^leader_active\\{[^}]*role=\"market-data\"[^}]*} (\\S+)$", Pattern.MULTILINE);
    static final Pattern LEADER_EPOCH =
            Pattern.compile("^leader_epoch\\{[^}]*role=\"market-data\"[^}]*} (\\S+)$", Pattern.MULTILINE);

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

    @Container
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    @Container
    static final KafkaContainer KAFKA =
            new KafkaContainer("apache/kafka:4.4.0").withEnv("KAFKA_HEAP_OPTS", "-Xms256m -Xmx256m");

    @Container
    static final GenericContainer<?> APICURIO = new GenericContainer<>("apicurio/apicurio-registry:3.3.6")
            .withExposedPorts(8080, 9000)
            .withEnv("JAVA_OPTS_APPEND", "-Xms256m -Xmx256m")
            .waitingFor(Wait.forHttp("/health/ready").forPort(9000).withStartupTimeout(Duration.ofMinutes(2)));

    /** A minute bar as it arrived on {@code md.bars.1m}. */
    record SeenBar(String symbol, Instant start, long epoch, boolean backfill, Instant sentAt) {}

    final List<ChildProcess> processes = new ArrayList<>();
    final List<SeenBar> seen = new CopyOnWriteArrayList<>();
    volatile boolean consuming = true;

    static String registryUrl() {
        return "http://" + APICURIO.getHost() + ":" + APICURIO.getMappedPort(8080) + "/apis/registry/v3";
    }

    /** What scripts/kafka-topics.sh and scripts/schema-register.sh do before the services run. */
    @BeforeAll
    static void createTopicsAndSchemas() throws Exception {
        try (Admin admin =
                Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            List<NewTopic> topics = Stream.of(
                            Topics.MD_TRADES,
                            Topics.MD_QUOTES,
                            Topics.MD_ORDERBOOK,
                            Topics.MD_BARS_1M,
                            Topics.MD_BARS_AGG)
                    .flatMap(topic -> Stream.of(topic, topic + ".DLT"))
                    .map(topic -> new NewTopic(topic, 6, (short) 1))
                    .toList();
            admin.createTopics(topics).all().get();
        }
        register(Topics.MD_TRADES, "MarketTrade.avsc");
        register(Topics.MD_QUOTES, "MarketQuote.avsc");
        register(Topics.MD_ORDERBOOK, "OrderBookSnapshot.avsc");
        register(Topics.MD_BARS_1M, "Bar.avsc");
        register(Topics.MD_BARS_AGG, "Bar.avsc");
        EventClasses.trust();
    }

    static void register(String topic, String file) throws IOException, InterruptedException {
        // Tests run in services/market-data.
        String schema = JSON.readTree(
                        Files.readString(Path.of("../../libs/events-schema/src/main/avro/marketdata", file)))
                .toString();
        var body = JSON.createObjectNode();
        body.put("artifactId", topic + "-value");
        body.put("artifactType", "AVRO");
        var content = body.putObject("firstVersion").putObject("content");
        content.put("content", schema);
        content.put("contentType", "application/json");
        HttpResponse<String> response = ChildProcess.HTTP.send(
                HttpRequest.newBuilder(URI.create(registryUrl()
                                + "/groups/default/artifacts?ifExists=FIND_OR_CREATE_VERSION&canonical=true"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }

    @AfterEach
    void stopAll() {
        consuming = false;
        processes.reversed().forEach(ChildProcess::close);
    }

    ChildProcess startMock() {
        int port = ChildProcess.freePort();
        ChildProcess mock = ChildProcess.start(
                "alpaca-mock",
                port,
                List.of("-jar", System.getProperty("failover.alpaca-mock-jar")),
                List.of("--server.port=" + port, "--mock.websocket-port=-1", "--mock.replay.align-start=false"));
        processes.add(mock);
        mock.awaitHttp("/actuator/health", Duration.ofSeconds(60));
        return mock;
    }

    ChildProcess startInstance(String name, ChildProcess mock) {
        int port = ChildProcess.freePort();
        String alpaca = "localhost:" + mock.port;
        List<String> args = new ArrayList<>(List.of(
                "--server.port=" + port,
                "--spring.profiles.active=mock",
                // No Nacos, no Vault (see no-nacos.properties): settings are passed here instead.
                "--spring.cloud.nacos.config.enabled=false",
                "--spring.cloud.nacos.discovery.enabled=false",
                "--spring.cloud.vault.enabled=false",
                "--spring.config.on-not-found=ignore",
                "--alpaca.key-id=test-key",
                "--alpaca.secret-key=test-secret",
                "--alpaca.trading-url=http://" + alpaca,
                "--alpaca.data-url=http://" + alpaca,
                "--alpaca.market-data-stream-url=ws://" + alpaca + "/v1beta3/crypto/us",
                "--alpaca.trade-updates-stream-url=ws://" + alpaca + "/stream",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.flyway.create-schemas=true",
                "--spring.data.redis.host=" + REDIS.getHost(),
                "--spring.data.redis.port=" + REDIS.getFirstMappedPort(),
                "--spring.kafka.bootstrap-servers=" + KAFKA.getBootstrapServers(),
                "--apicurio.registry.url=" + registryUrl(),
                "--spring.main.banner-mode=off"));
        for (int i = 0; i < SYMBOLS.size(); i++) {
            args.add("--market-data.subscriptions[" + i + "]=" + SYMBOLS.get(i));
        }
        ChildProcess instance = ChildProcess.start(
                name,
                port,
                List.of(
                        "-cp",
                        System.getProperty("failover.service-classpath"),
                        "com.cryptotrading.marketdata.MarketDataApplication"),
                args);
        processes.add(instance);
        instance.awaitHttp("/actuator/prometheus", Duration.ofMinutes(2));
        return instance;
    }

    static boolean isLeader(ChildProcess instance) {
        return instance.get("/actuator/prometheus")
                .map(LEADER_ACTIVE::matcher)
                .filter(Matcher::find)
                .map(matcher -> Double.parseDouble(matcher.group(1)) == 1.0)
                .orElse(false);
    }

    static long epoch(ChildProcess instance) {
        return instance.get("/actuator/prometheus")
                .map(LEADER_EPOCH::matcher)
                .filter(Matcher::find)
                .map(matcher -> (long) Double.parseDouble(matcher.group(1)))
                .orElse(0L);
    }

    /** Reads every partition of md.bars.1m from the start, in the background. */
    void consumeBars() {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "failover-it");
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,
                "io.apicurio.registry.serde.avro.AvroKafkaDeserializer");
        properties.put("apicurio.registry.url", registryUrl());
        properties.put("apicurio.registry.use-specific-avro-reader", "true");
        Thread.ofVirtual().name("bars-consumer").start(() -> {
            try (KafkaConsumer<String, Object> consumer = new KafkaConsumer<>(properties)) {
                consumer.subscribe(List.of(Topics.MD_BARS_1M));
                while (consuming) {
                    for (ConsumerRecord<String, Object> record : consumer.poll(Duration.ofMillis(200))) {
                        if (record.value() instanceof Bar bar) {
                            seen.add(new SeenBar(
                                    bar.getSymbol(),
                                    bar.getStartTime(),
                                    EventHeaders.leaderEpoch(record.headers()).orElse(0),
                                    EventHeaders.isBackfill(record.headers()),
                                    Instant.ofEpochMilli(record.timestamp())));
                        }
                    }
                }
            }
        });
    }

    List<SeenBar> live(String symbol, long epoch) {
        return seen.stream()
                .filter(bar -> bar.symbol().equals(symbol) && bar.epoch() == epoch && !bar.backfill())
                .toList();
    }

    /** Bar start times alpaca-mock has for a symbol in [from, to]. */
    static NavigableSet<Instant> mockBars(ChildProcess mock, String symbol, Instant from, Instant to) {
        String body = mock.get("/v1beta3/crypto/us/bars?timeframe=1Min&limit=10000&symbols="
                        + URLEncoder.encode(symbol, StandardCharsets.UTF_8) + "&start=" + from + "&end=" + to)
                .orElseThrow();
        NavigableSet<Instant> starts = new TreeSet<>();
        for (JsonNode bar : JSON.readTree(body).path("bars").path(symbol)) {
            starts.add(Instant.parse(bar.path("t").asString()));
        }
        return starts;
    }

    @Test
    void killedLeaderIsReplacedWithinThirtySecondsAndTheBarsHaveNoGap() {
        consumeBars();
        ChildProcess mock = startMock();
        ChildProcess a = startInstance("market-data-a", mock);
        await().atMost(Duration.ofSeconds(30)).until(() -> isLeader(a));
        long epochA = epoch(a);
        ChildProcess b = startInstance("market-data-b", mock);
        assertThat(isLeader(b)).isFalse();

        // The first live bar shows when bars arrive after their minute: kill just before the next one is due.
        await().atMost(Duration.ofSeconds(150))
                .until(() -> !live("BTC/USD", epochA).isEmpty());
        SeenBar first = live("BTC/USD", epochA).getFirst();
        Duration delay = Duration.between(first.start().plus(Duration.ofMinutes(1)), first.sentAt());
        Instant due = Instant.now().truncatedTo(ChronoUnit.MINUTES).plus(Duration.ofMinutes(1));
        if (due.plus(delay).minusSeconds(3).isBefore(Instant.now().plusSeconds(3))) {
            due = due.plus(Duration.ofMinutes(1));
        }
        // The bar of the minute before `due` arrives about 3 s after the kill: the old leader never gets it.
        Instant killAt = due.plus(delay).minusSeconds(3);
        Instant missedMinute = due.minus(Duration.ofMinutes(1));
        ChildProcess.pause(Duration.between(Instant.now(), killAt));

        Instant killed = Instant.now();
        a.kill();
        await().atMost(TAKEOVER_LIMIT).pollInterval(Duration.ofMillis(200)).until(() -> isLeader(b));
        Duration takeover = Duration.between(killed, Instant.now());
        long epochB = epoch(b);
        System.out.printf(
                "FAILOVER bar delay %d ms, killed at %s, takeover %d ms, epoch %d -> %d, missed minute %s%n",
                delay.toMillis(), killed, takeover.toMillis(), epochA, epochB, missedMinute);

        assertThat(takeover).isLessThan(TAKEOVER_LIMIT);
        assertThat(epochB).isGreaterThan(epochA);

        // Wait for a live bar of the new leader after the missed minute: everything before it must be there.
        await().atMost(Duration.ofSeconds(150))
                .until(() -> live("BTC/USD", epochB).stream()
                        .anyMatch(bar -> bar.start().isAfter(missedMinute)));
        ChildProcess.pause(Duration.ofSeconds(5));

        assertThat(seen)
                .as("the missed bar was backfilled by the new leader")
                .anyMatch(bar -> bar.symbol().equals("BTC/USD")
                        && bar.start().equals(missedMinute)
                        && bar.backfill()
                        && bar.epoch() == epochB);
        for (String symbol : SYMBOLS) {
            Instant from = live(symbol, epochA).stream()
                    .map(SeenBar::start)
                    .min(Instant::compareTo)
                    .orElseThrow();
            Instant to = live(symbol, epochB).stream()
                    .map(SeenBar::start)
                    .filter(start -> start.isAfter(missedMinute))
                    .min(Instant::compareTo)
                    .orElse(missedMinute.plus(Duration.ofMinutes(1)));
            NavigableSet<Instant> expected = mockBars(mock, symbol, from, to);
            NavigableSet<Instant> received = seen.stream()
                    .filter(bar -> bar.symbol().equals(symbol))
                    .map(SeenBar::start)
                    .filter(start -> !start.isBefore(from) && !start.isAfter(to))
                    .collect(Collectors.toCollection(TreeSet::new));
            System.out.printf("FAILOVER %s expected %s received %s%n", symbol, expected, received);
            assertThat(expected).as("alpaca-mock has bars for %s", symbol).isNotEmpty();
            assertThat(received)
                    .as("bars of %s from %s to %s", symbol, from, to)
                    .containsAll(expected);
        }
    }
}
