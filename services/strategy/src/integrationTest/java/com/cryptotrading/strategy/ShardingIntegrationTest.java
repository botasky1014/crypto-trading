package com.cryptotrading.strategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.strategy.client.MemberLeases;
import com.cryptotrading.strategy.model.dto.BarData;
import com.cryptotrading.strategy.model.enums.BarTimeframe;
import com.cryptotrading.strategy.scheduler.Runners;
import com.redis.testcontainers.RedisContainer;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Sharding of running instances over strategy service instances (design.md 5.7.2, P7-T05), with several instances of
 * the application in this JVM against one PostgreSQL and one Redis: every RUNNING instance runs on exactly one of them;
 * when one leaves, the others take its instances over from the snapshot and read the bars they missed from market-data
 * (a local stand-in), without losing or repeating a bar; a new one takes its share. Live bars are handed to the
 * runners directly (what the Kafka listener does).
 */
@Testcontainers
class ShardingIntegrationTest {

    static final int INSTANCES = 10;

    @Container
    static final PostgreSQLContainer POSTGRES = PostgresContainer.create();

    @Container
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    final List<ConfigurableApplicationContext> apps = new ArrayList<>();
    MarketDataStandIn marketData;
    StringRedisTemplate redis;
    /** Start of the first bar: a recent 5-minute boundary, so every bar is in the past. */
    Instant t0;

    @BeforeEach
    void setUp() throws IOException {
        marketData = new MarketDataStandIn();
        LettuceConnectionFactory connections =
                new LettuceConnectionFactory(REDIS.getHost(), REDIS.getFirstMappedPort());
        connections.afterPropertiesSet();
        redis = new StringRedisTemplate(connections);
        redis.afterPropertiesSet();
        redis.getConnectionFactory().getConnection().serverCommands().flushAll();
        t0 = Instant.now().truncatedTo(ChronoUnit.HOURS).minus(Duration.ofHours(2));
    }

    @AfterEach
    void tearDown() {
        apps.forEach(ConfigurableApplicationContext::close);
        marketData.close();
    }

    @Test
    void instancesAreSplitWithoutOverlapAndTakenOverWithTheirMissedBars() throws IOException {
        ConfigurableApplicationContext a = start();
        insertRunning(a);
        ConfigurableApplicationContext b = start();
        Set<Long> all =
                new HashSet<>(LongStream.rangeClosed(1, INSTANCES).boxed().toList());

        awaitSplit(all, a, b);
        assertOwnersMatch(a, b);

        // Live bars reach both service instances; each runner keeps its pair's.
        live(bar(0, "100"), a, b);
        live(bar(1, "101"), a, b);
        live(bar(2, "102"), a, b);
        awaitStates(all, List.of(entry(0, "100"), entry(1, "101"), entry(2, "102")));

        // a leaves. Meanwhile bar 2 changed and bar 3 appeared; nobody hands them to the runners live, so only the
        // instances b takes over see them, through market-data's history from their last bar (2).
        Set<Long> moved = runners(a).ids();
        marketData.bars.put(at(0), "100");
        marketData.bars.put(at(1), "101");
        marketData.bars.put(at(2), "102.5");
        marketData.bars.put(at(3), "103");
        String leaving = a.getBean(MemberLeases.class).self();
        stop(a);
        // An orderly stop gives the lease up at once (it would otherwise only expire after the lease TTL).
        assertThat(redis.hasKey("strategy:instances:" + leaving)).isFalse();

        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(runners(b).ids()).isEqualTo(all));
        awaitStates(moved, List.of(entry(0, "100"), entry(1, "101"), entry(2, "102.5"), entry(3, "103")));
        assertThat(marketData.requests)
                .hasSize(moved.size())
                .allSatisfy(query -> assertThat(query)
                        .contains("tf=5m")
                        .contains("from=" + at(2))
                        .endsWith("auth=Bearer svc-strategy"));
        assertOwnersMatch(b);

        // The next live bar: once, after the caught-up ones.
        live(bar(4, "104"), b);
        awaitStates(
                moved, List.of(entry(0, "100"), entry(1, "101"), entry(2, "102.5"), entry(3, "103"), entry(4, "104")));
        Set<Long> stayed = new HashSet<>(all);
        stayed.removeAll(moved);
        awaitStates(stayed, List.of(entry(0, "100"), entry(1, "101"), entry(2, "102"), entry(4, "104")));

        // A new service instance takes its share; still no overlap, no gap.
        ConfigurableApplicationContext c = start();
        awaitSplit(all, b, c);
        assertOwnersMatch(b, c);
    }

    @Test
    void pausedAndDeletedInstancesStopRunning() throws IOException {
        ConfigurableApplicationContext a = start();
        insertRunning(a);
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(runners(a).ids()).hasSize(INSTANCES));

        JdbcTemplate jdbc = a.getBean(JdbcTemplate.class);
        jdbc.update("UPDATE strategy_instance SET status = 'PAUSED', version = version + 1 WHERE id IN (1, 2)");
        jdbc.update("UPDATE strategy_instance SET status = 'DELETED', version = version + 1 WHERE id = 3");

        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() ->
                        assertThat(runners(a).ids()).hasSize(INSTANCES - 3).doesNotContain(1L, 2L, 3L));
    }

    // ---- helpers ----

    ConfigurableApplicationContext start() throws IOException {
        Properties defaults = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/no-nacos.properties")) {
            defaults.load(in);
        }
        Map<String, Object> properties = new HashMap<>();
        defaults.forEach((key, value) -> properties.put(key.toString(), value));
        properties.put("server.port", "0");
        properties.put("spring.datasource.url", POSTGRES.getJdbcUrl());
        properties.put("spring.datasource.username", POSTGRES.getUsername());
        properties.put("spring.datasource.password", POSTGRES.getPassword());
        properties.put("spring.data.redis.host", REDIS.getHost());
        properties.put("spring.data.redis.port", REDIS.getFirstMappedPort());
        properties.put("strategy.runtime.enabled", "true");
        properties.put("spring.main.allow-bean-definition-overriding", "true");
        properties.put("strategy.runtime.rebalance-interval", "300ms");
        properties.put("strategy.runtime.lease-ttl", "2s");
        properties.put("crypto-trading.internal-client.token-uri", marketData.url() + "/token");
        properties.put("crypto-trading.internal-client.urls.market-data", marketData.url());
        String[] args = properties.entrySet().stream()
                .map(entry -> "--" + entry.getKey() + "=" + entry.getValue())
                .toArray(String[]::new);
        ConfigurableApplicationContext app =
                new SpringApplicationBuilder(StrategyApplication.class, RecordingLogics.class).run(args);
        apps.add(app);
        return app;
    }

    void stop(ConfigurableApplicationContext app) {
        app.close();
        apps.remove(app);
    }

    void insertRunning(ConfigurableApplicationContext app) {
        JdbcTemplate jdbc = app.getBean(JdbcTemplate.class);
        jdbc.execute("TRUNCATE signal, strategy_instance RESTART IDENTITY CASCADE");
        for (int i = 1; i <= INSTANCES; i++) {
            jdbc.update("""
                    INSERT INTO strategy_instance (user_id, type, symbol, params, status, started_at,
                                                   created_at, created_by, updated_at, updated_by)
                    VALUES (?, 'MA_CROSS', 'BTC/USD',
                            '{"timeframe":"5m","fastPeriod":5,"slowPeriod":20,"amount":"25"}', 'RUNNING', now(),
                            now(), 'test', now(), 'test')
                    """, "user-" + (i % 3));
        }
    }

    static Runners runners(ConfigurableApplicationContext app) {
        return app.getBean(Runners.class);
    }

    /** The service instances together run every id, each id on one of them. */
    static void awaitSplit(Set<Long> all, ConfigurableApplicationContext... apps) {
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            List<Long> running = new ArrayList<>();
            for (ConfigurableApplicationContext app : apps) {
                running.addAll(runners(app).ids());
            }
            assertThat(running).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(all);
        });
    }

    /** Every running instance's snapshot names the service instance that runs it. */
    void assertOwnersMatch(ConfigurableApplicationContext... apps) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            for (ConfigurableApplicationContext app : apps) {
                String self = app.getBean(MemberLeases.class).self();
                for (long id : runners(app).ids()) {
                    assertThat(redis.opsForHash().get("strategy:state:" + id, "owner"))
                            .as("owner of " + id)
                            .isEqualTo(self);
                }
            }
        });
    }

    void awaitStates(Set<Long> ids, List<String> expected) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            for (long id : ids) {
                Object state = redis.opsForHash().get("strategy:state:" + id, "state");
                assertThat(state).as("snapshot of " + id).isNotNull();
                assertThat(RecordingLogics.parse(state.toString()))
                        .as("bars of " + id)
                        .containsExactlyElementsOf(expected);
            }
        });
    }

    static void live(BarData bar, ConfigurableApplicationContext... apps) {
        for (ConfigurableApplicationContext app : apps) {
            runners(app).dispatch(bar);
        }
    }

    Instant at(int index) {
        return t0.plus(Duration.ofMinutes(5L * index));
    }

    BarData bar(int index, String close) {
        BigDecimal price = new BigDecimal(close);
        return new BarData("BTC/USD", BarTimeframe.M5, at(index), price, price, price, price, BigDecimal.ONE);
    }

    String entry(int index, String close) {
        return at(index) + "=" + close;
    }
}
