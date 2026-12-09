package com.cryptotrading.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.events.ledger.BalanceChanged;
import com.redis.testcontainers.RedisContainer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * One PostgreSQL and one Redis for every ledger integration test (started once per test JVM, removed by
 * Testcontainers at exit), and the settings of a ledger without Nacos, Vault, Kafka or a real Alpaca.
 */
public final class LedgerTestInfrastructure {

    /**
     * Every test class has its own cached Spring context with a pool of up to 10 connections, all on this one
     * database: more connections than PostgreSQL's default of 100 (P5-T10 added ConcurrentFreezeScenarioTest).
     */
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
                    DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"))
            .withCommand("postgres", "-c", "max_connections=300");

    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    static {
        POSTGRES.start();
        REDIS.start();
    }

    private LedgerTestInfrastructure() {}

    /** Every setting a test ledger needs. */
    public static Map<String, Object> properties() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("spring.datasource.url", POSTGRES.getJdbcUrl());
        properties.put("spring.datasource.username", POSTGRES.getUsername());
        properties.put("spring.datasource.password", POSTGRES.getPassword());
        properties.put("spring.flyway.create-schemas", "true");
        properties.put("spring.data.redis.host", REDIS.getHost());
        properties.put("spring.data.redis.port", REDIS.getFirstMappedPort());
        // Also in no-nacos.properties: Spring tests need them there (read before dynamic properties); a context
        // started by hand gets them as command line arguments.
        properties.put("spring.cloud.nacos.config.enabled", "false");
        properties.put("spring.cloud.nacos.discovery.enabled", "false");
        properties.put("spring.cloud.vault.enabled", "false");
        properties.put("spring.config.on-not-found", "ignore");
        properties.put("alpaca.key-id", "test-key");
        properties.put("alpaca.secret-key", "test-secret");
        // Nothing may reach a real endpoint.
        properties.put("alpaca.trading-url", "http://localhost:1");
        properties.put("alpaca.data-url", "http://localhost:1");
        properties.put("ledger.platform-init.at-startup", "false");
        // No Kafka: events stay in the outbox table, where the tests read them.
        properties.put("crypto-trading.outbox.enabled", "false");
        properties.put("spring.kafka.bootstrap-servers", "localhost:1");
        // Listeners (order.events) do not start; tests call them directly.
        properties.put("spring.kafka.listener.auto-startup", "false");
        properties.put("apicurio.registry.url", "http://localhost:1/apis/registry/v3");
        return properties;
    }

    public static void register(DynamicPropertyRegistry registry) {
        properties().forEach((name, value) -> registry.add(name, () -> value));
    }

    /**
     * Empties the ledger. TRUNCATE: the append-only trigger refuses DELETE on ledger_entry. Not shedlock: ShedLock's
     * provider remembers that it inserted a lock row and would never get the lock again (release with UPDATE).
     */
    public static void truncate(JdbcTemplate jdbc) {
        jdbc.execute(
                "TRUNCATE ledger_entry, account_balance, balance_freeze, outbox, audit_outbox, reconcile_diff, reconcile_run,"
                        + " consumed_event, position, position_pending_leg, pnl_daily, equity_snapshot,"
                        + " portfolio_account");
        jdbc.update("UPDATE shedlock SET lock_until = locked_at");
    }

    /** The BalanceChanged events in the outbox, in the order they were written. */
    public static List<BalanceChanged> events(JdbcTemplate jdbc) {
        return jdbc.query("SELECT payload FROM outbox WHERE topic = 'ledger.events' ORDER BY id", (rs, row) -> {
            try {
                return BalanceChanged.getDecoder().decode(rs.getBytes("payload"));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /**
     * Fails the test if the ledger now breaks invariant 1 or 3, or a balance differs from its last BalanceChanged event
     * (one event per change of the row).
     */
    public static void assertConsistent(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForList(
                        "SELECT tx_id::text FROM ledger_entry GROUP BY tx_id, asset HAVING sum(amount) <> 0",
                        String.class))
                .as("invariant 1")
                .isEmpty();
        assertThat(jdbc.queryForList("""
                        SELECT b.user_id || ':' || b.asset FROM account_balance b
                        LEFT JOIN ledger_entry e ON e.user_id = b.user_id AND e.asset = b.asset
                        GROUP BY b.user_id, b.asset, b.available, b.frozen
                        HAVING b.available <> coalesce(sum(e.amount) FILTER (WHERE e.account_type = 'AVAILABLE'), 0)
                            OR b.frozen <> coalesce(sum(e.amount) FILTER (WHERE e.account_type = 'FROZEN'), 0)
                        """, String.class)).as("invariant 3").isEmpty();
        List<BalanceChanged> events = events(jdbc);
        jdbc.query("SELECT user_id, asset, available, frozen, version FROM account_balance", rs -> {
            String user = rs.getString("user_id");
            String asset = rs.getString("asset");
            List<BalanceChanged> mine = events.stream()
                    .filter(e -> e.getUserId().equals(user) && e.getAsset().equals(asset))
                    .toList();
            // One event per change of the row; the last one shows the current balance.
            assertThat(mine).as(user + ":" + asset).hasSize((int) rs.getLong("version"));
            if (!mine.isEmpty()) {
                BalanceChanged last = mine.getLast();
                assertThat(last.getAvailable()).isEqualByComparingTo(rs.getBigDecimal("available"));
                assertThat(last.getFrozen()).isEqualByComparingTo(rs.getBigDecimal("frozen"));
                assertThat(last.getBalanceVersion()).isEqualTo(rs.getLong("version"));
            }
        });
    }
}
