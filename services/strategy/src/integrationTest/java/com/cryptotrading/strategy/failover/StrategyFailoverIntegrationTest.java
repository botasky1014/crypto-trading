package com.cryptotrading.strategy.failover;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.events.EventClasses;
import com.cryptotrading.events.strategy.StrategySignal;
import com.cryptotrading.strategy.PostgresContainer;
import com.redis.testcontainers.RedisContainer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Migration of strategy instances (design.md 5.7.2, P7-T11): two strategy service instances run as separate processes
 * against PostgreSQL and Redis, with ten running DCA instances (1h) split between them. The one running more of them
 * is killed (kill -9: its lease stays in Redis until its TTL ends) a few seconds before the next buy of every instance
 * is due, so that buy falls due while the killed instance's share has no runner.
 *
 * <p>Expected: the other instance runs all ten within 30 seconds; every due buy is decided exactly once, i.e. one signal
 * row and one {@code strategy.signals} message per instance and due time, the buys missed during the outage made up
 * once by the new owner, and nothing more afterwards. Orders follow one per signal: the executor places them with the
 * signal id as the idempotency key (P7-T09, StrategyIntegrationTest). No Kafka: the signals stay in the outbox table.
 */
@Testcontainers
class StrategyFailoverIntegrationTest {

    static final int INSTANCES = 10;
    static final Duration TAKEOVER_LIMIT = Duration.ofSeconds(30);
    /** Time from inserting the instances to their second due buy. */
    static final Duration SECOND_BUY_AFTER = Duration.ofSeconds(35);
    /** How long before the second due buy the instance is killed (less than the lease TTL, 15 s). */
    static final Duration KILL_BEFORE_DUE = Duration.ofSeconds(8);

    static final Pattern RUNNERS = Pattern.compile("^strategy_runners_active(\\{[^}]*})? (\\S+)$", Pattern.MULTILINE);

    @Container
    static final PostgreSQLContainer POSTGRES = PostgresContainer.create();

    @Container
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    final List<ChildProcess> processes = new ArrayList<>();
    JdbcTemplate jdbc;
    StringRedisTemplate redis;

    @BeforeAll
    static void trustEvents() {
        EventClasses.trust();
    }

    @AfterEach
    void stopAll() {
        processes.reversed().forEach(ChildProcess::close);
    }

    @Test
    void killedInstanceIsTakenOverWithoutRepeatingOrMissingBuys() {
        connect();
        ChildProcess a = startInstance("strategy-a");
        String leaseA = awaitNewLease(Set.of());
        ChildProcess b = startInstance("strategy-b");
        String leaseB = awaitNewLease(Set.of(leaseA));
        Map<ChildProcess, String> leases = Map.of(a, leaseA, b, leaseB);

        // Started 1h - 35 s ago: the first buy (due at the start) is made at once, the second is due in 35 s.
        Instant inserted = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Instant startedAt = inserted.minus(Duration.ofHours(1)).plus(SECOND_BUY_AFTER);
        Instant secondDue = startedAt.plus(Duration.ofHours(1));
        insertRunning(startedAt);

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(runners(a) + runners(b)).isEqualTo(INSTANCES);
            assertThat(signalsDueAt(startedAt)).isEqualTo(INSTANCES);
        });
        ChildProcess killed = runners(a) >= runners(b) ? a : b;
        ChildProcess survivor = killed == a ? b : a;
        Set<Long> moved = owned(leases.get(killed));
        assertThat(moved).isNotEmpty().hasSize(runners(killed));
        assertThat(Instant.now()).as("set up in time").isBefore(secondDue.minus(KILL_BEFORE_DUE));

        ChildProcess.pause(Duration.between(Instant.now(), secondDue.minus(KILL_BEFORE_DUE)));
        Instant killedAt = Instant.now();
        killed.kill();

        await().atMost(TAKEOVER_LIMIT).pollInterval(Duration.ofMillis(200)).until(() -> runners(survivor) == INSTANCES);
        Duration takeover = Duration.between(killedAt, Instant.now());
        Instant takenOver = Instant.now();
        System.out.printf(
                "STRATEGY FAILOVER: %d of %d instances moved, taken over after %d ms (buy due %d ms after the kill)%n",
                moved.size(),
                INSTANCES,
                takeover.toMillis(),
                Duration.between(killedAt, secondDue).toMillis());
        assertThat(takeover).isLessThan(TAKEOVER_LIMIT);
        assertThat(takenOver).as("the buy fell due during the outage").isAfter(secondDue);

        // Every instance's second buy: on time where the survivor ran it, made up after the takeover where it moved.
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(signalsDueAt(secondDue)).isEqualTo(INSTANCES));
        assertThat(owned(leases.get(survivor))).hasSize(INSTANCES);
        for (long id : moved) {
            Timestamp created = jdbc.queryForObject(
                    "SELECT created_at FROM strategy.signal WHERE instance_id = ? AND triggered_at = ?",
                    Timestamp.class,
                    id,
                    Timestamp.from(secondDue));
            assertThat(created.toInstant())
                    .as("made up by the new owner of " + id)
                    .isAfter(secondDue.plusSeconds(1));
        }

        // A while later: still one decision per due buy, one message per decision.
        ChildProcess.pause(Duration.ofSeconds(5));
        List<Map<String, Object>> perInstance = jdbc.queryForList("""
                SELECT instance_id, count(*) AS signals, count(DISTINCT triggered_at) AS due_times
                FROM strategy.signal GROUP BY instance_id ORDER BY instance_id
                """);
        assertThat(perInstance).hasSize(INSTANCES).allSatisfy(row -> {
            assertThat(((Number) row.get("signals")).intValue())
                    .as(row.toString())
                    .isEqualTo(2);
            assertThat(((Number) row.get("due_times")).intValue())
                    .as(row.toString())
                    .isEqualTo(2);
        });
        Set<String> signalIds = new HashSet<>(jdbc.queryForList("SELECT id FROM strategy.signal", String.class));
        List<StrategySignal> messages = outboxSignals();
        assertThat(messages).hasSize(2 * INSTANCES);
        assertThat(messages.stream().map(StrategySignal::getSignalId).collect(Collectors.toSet()))
                .isEqualTo(signalIds);
    }

    // ---- processes ----

    ChildProcess startInstance(String name) {
        int port = ChildProcess.freePort();
        List<String> args = List.of(
                "--server.port=" + port,
                // No Nacos, no Vault (see no-nacos.properties): settings are passed here instead.
                "--spring.cloud.nacos.config.enabled=false",
                "--spring.cloud.nacos.discovery.enabled=false",
                "--spring.cloud.vault.enabled=false",
                "--spring.config.on-not-found=ignore",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.flyway.create-schemas=true",
                "--spring.data.redis.host=" + REDIS.getHost(),
                "--spring.data.redis.port=" + REDIS.getFirstMappedPort(),
                // Signals stay in the outbox table; no Kafka listeners, no executor (no order, no ledger).
                "--crypto-trading.outbox.enabled=false",
                "--spring.kafka.listener.auto-startup=false",
                "--spring.kafka.bootstrap-servers=localhost:1",
                "--apicurio.registry.url=http://localhost:1/apis/registry/v3",
                "--strategy.executor.enabled=false",
                // DCA reads no bars: market-data and Keycloak are never called.
                "--crypto-trading.internal-client.client-secret=unused",
                "--crypto-trading.internal-client.token-uri=http://localhost:1/token",
                "--crypto-trading.internal-client.urls.market-data=http://localhost:1",
                "--spring.main.banner-mode=off");
        ChildProcess instance = ChildProcess.start(
                name,
                port,
                List.of(
                        "-cp",
                        System.getProperty("failover.service-classpath"),
                        "com.cryptotrading.strategy.StrategyApplication"),
                args);
        processes.add(instance);
        instance.awaitHttp("/actuator/prometheus", Duration.ofMinutes(2));
        return instance;
    }

    /** Runners of a service instance ({@code strategy_runners_active}); 0 when it does not answer. */
    static int runners(ChildProcess instance) {
        return instance.get("/actuator/prometheus")
                .map(RUNNERS::matcher)
                .filter(Matcher::find)
                .map(matcher -> (int) Double.parseDouble(matcher.group(2)))
                .orElse(0);
    }

    /** The lease id of the service instance just started: the one not in {@code known}. */
    String awaitNewLease(Set<String> known) {
        return await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> redis.keys("strategy:instances:*").stream()
                                .map(key -> key.substring("strategy:instances:".length()))
                                .filter(id -> !known.contains(id))
                                .findFirst(),
                        Optional::isPresent)
                .orElseThrow();
    }

    // ---- data ----

    void connect() {
        jdbc = new JdbcTemplate(
                new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        LettuceConnectionFactory connections =
                new LettuceConnectionFactory(REDIS.getHost(), REDIS.getFirstMappedPort());
        connections.afterPropertiesSet();
        redis = new StringRedisTemplate(connections);
        redis.afterPropertiesSet();
        // Pair rules as market-data writes them: DCA checks the minimum order value before each buy.
        redis.opsForHash()
                .put(
                        "md:assets",
                        "BTC/USD",
                        "{\"symbol\":\"BTC/USD\",\"status\":\"ACTIVE\",\"minOrderSize\":\"0.0001\","
                                + "\"qtyIncrement\":\"0.000001\",\"priceIncrement\":\"0.01\","
                                + "\"minOrderNotional\":\"10\"}");
    }

    void insertRunning(Instant startedAt) {
        for (int i = 1; i <= INSTANCES; i++) {
            jdbc.update("""
                    INSERT INTO strategy.strategy_instance (user_id, type, symbol, params, status, started_at,
                                                            created_at, created_by, updated_at, updated_by)
                    VALUES (?, 'DCA', 'BTC/USD', '{"interval":"1h","amount":"15"}', 'RUNNING', ?,
                            now(), 'test', now(), 'test')
                    """, "user-" + (i % 3), Timestamp.from(startedAt));
        }
    }

    /** Instances whose snapshot names this lease as its owner. */
    Set<Long> owned(String lease) {
        Set<Long> ids = new HashSet<>();
        for (String key : redis.keys("strategy:state:*")) {
            if (lease.equals(redis.opsForHash().get(key, "owner"))) {
                ids.add(Long.parseLong(key.substring("strategy:state:".length())));
            }
        }
        return ids;
    }

    int signalsDueAt(Instant due) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM strategy.signal WHERE triggered_at = ?", Integer.class, Timestamp.from(due));
    }

    List<StrategySignal> outboxSignals() {
        return jdbc.query(
                "SELECT payload FROM strategy.outbox WHERE topic = 'strategy.signals' ORDER BY id", (rs, row) -> {
                    try {
                        return StrategySignal.getDecoder().decode(rs.getBytes("payload"));
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                });
    }
}
