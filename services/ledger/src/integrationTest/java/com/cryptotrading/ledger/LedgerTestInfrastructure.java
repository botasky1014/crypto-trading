package com.cryptotrading.ledger;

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

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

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
        jdbc.execute("TRUNCATE ledger_entry, account_balance, balance_freeze, outbox, reconcile_diff, reconcile_run");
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
}
