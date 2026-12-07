package com.cryptotrading.ledger.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.error.AlpacaUnavailableException;
import com.cryptotrading.alpaca.model.trading.Account;
import com.cryptotrading.alpaca.model.trading.Position;
import com.cryptotrading.ledger.model.dto.PlatformInitResult;
import com.redis.testcontainers.RedisContainer;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * PLATFORM initialization (P4-T02) and the ledger tables against real PostgreSQL (Flyway V1) and Redis (the
 * Alpaca rate limiter). Alpaca's client is a mock holding alpaca-mock's default account: 100,000 USD, 0.5 BTC,
 * 5 ETH.
 */
@SpringBootTest(
        properties = {
            "alpaca.key-id=test-key",
            "alpaca.secret-key=test-secret",
            // Nothing may reach a real endpoint even if the mock were missing.
            "alpaca.trading-url=http://localhost:1",
            "alpaca.data-url=http://localhost:1",
            "ledger.platform-init.at-startup=false",
            // No Kafka here: nothing is published, the outbox dispatcher only polls its (empty) table.
            "spring.kafka.bootstrap-servers=localhost:1",
            "apicurio.registry.url=http://localhost:1/apis/registry/v3",
            "spring.flyway.create-schemas=true"
        })
@TestPropertySource(locations = "classpath:no-nacos.properties")
@Testcontainers
class PlatformInitIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

    @Container
    @ServiceConnection
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    static final String ACCOUNT_ID = "a3c1b0f4-5d8e-4b2a-9c6d-7e8f9a0b1c2d";

    @MockitoBean
    AlpacaTradingApi alpaca;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @Autowired
    PlatformInitJob job;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void emptyLedger() {
        // TRUNCATE: the append-only trigger refuses DELETE on ledger_entry.
        jdbc.execute("TRUNCATE ledger_entry, account_balance");
        given(alpaca.getAccount()).willReturn(account("100000"));
        given(alpaca.listPositions()).willReturn(List.of(position("BTCUSD", "0.5"), position("ETHUSD", "5")));
    }

    static Account account(String cash) {
        BigDecimal value = new BigDecimal(cash);
        return new Account(
                ACCOUNT_ID,
                "PA3MOCK00001",
                "ACTIVE",
                "ACTIVE",
                "USD",
                value,
                value,
                value,
                value,
                value,
                value,
                false,
                false,
                null);
    }

    static Position position(String symbol, String qty) {
        return new Position(
                "id-" + symbol,
                symbol,
                "CRYPTO",
                "crypto",
                new BigDecimal(qty),
                new BigDecimal(qty),
                "long",
                null,
                null,
                null,
                null,
                null);
    }

    private Map<String, BigDecimal> platformBalances() {
        return jdbc
                .query(
                        "SELECT asset, available, frozen FROM account_balance WHERE user_id = '0' ORDER BY asset",
                        (rs, row) -> {
                            assertThat(rs.getBigDecimal("frozen")).isZero();
                            return Map.entry(rs.getString("asset"), rs.getBigDecimal("available"));
                        })
                .stream()
                .collect(java.util.stream.Collectors.toMap(
                        Map.Entry::getKey,
                        e -> e.getValue().stripTrailingZeros(),
                        (a, b) -> a,
                        java.util.TreeMap::new));
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }

    @Test
    void platformGetsTheAlpacaAccountOnceWithBalancedEntries() {
        Optional<PlatformInitResult> first = job.runOnce();

        assertThat(first)
                .hasValueSatisfying(result -> assertThat(result.initialized()).isTrue());
        assertThat(platformBalances())
                .containsExactly(
                        Map.entry("BTC", new BigDecimal("0.5")),
                        Map.entry("ETH", new BigDecimal("5")),
                        Map.entry("USD", new BigDecimal("1E+5")));
        // One posting, two entries per asset: PLATFORM AVAILABLE +qty, EXTERNAL -qty.
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT tx_id) FROM ledger_entry", Long.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForList(
                        "SELECT DISTINCT entry_type || ':' || ref_type || ':' || ref_id FROM ledger_entry",
                        String.class))
                .containsExactly("BALANCE_INIT:ALPACA_ACCOUNT:" + ACCOUNT_ID);
        assertThat(count("ledger_entry")).isEqualTo(6);
        // Invariant 1: every posting sums to 0 per asset.
        assertThat(jdbc.queryForList(
                        "SELECT asset FROM ledger_entry GROUP BY tx_id, asset HAVING sum(amount) <> 0", String.class))
                .isEmpty();
        // Invariant 3: available + frozen equals the AVAILABLE and FROZEN entries of the account.
        assertThat(jdbc.queryForList("""
                        SELECT b.asset FROM account_balance b
                        LEFT JOIN ledger_entry e ON e.user_id = b.user_id AND e.asset = b.asset
                            AND e.account_type IN ('AVAILABLE', 'FROZEN')
                        GROUP BY b.user_id, b.asset, b.available, b.frozen
                        HAVING b.available + b.frozen <> coalesce(sum(e.amount), 0)
                        """, String.class)).isEmpty();
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM account_balance WHERE created_by = 'system:ledger' AND version = 0",
                        Long.class))
                .isEqualTo(3);

        // A restart: nothing written again, Alpaca not even asked.
        Optional<PlatformInitResult> second = job.runOnce();

        assertThat(second)
                .hasValueSatisfying(result -> assertThat(result.initialized()).isFalse());
        assertThat(count("ledger_entry")).isEqualTo(6);
        assertThat(count("account_balance")).isEqualTo(3);
        verify(alpaca, times(1)).getAccount();
    }

    @Test
    void instancesStartingTogetherInitializeOnce() throws Exception {
        int instances = 4;
        CountDownLatch start = new CountDownLatch(1);
        Callable<Optional<PlatformInitResult>> run = () -> {
            start.await();
            return job.runOnce();
        };
        ExecutorService executor = Executors.newFixedThreadPool(instances);
        try {
            List<Future<Optional<PlatformInitResult>>> results = new java.util.ArrayList<>();
            for (int i = 0; i < instances; i++) {
                results.add(executor.submit(run));
            }
            start.countDown();
            long initialized = 0;
            for (Future<Optional<PlatformInitResult>> result : results) {
                if (result.get().map(PlatformInitResult::initialized).orElse(false)) {
                    initialized++;
                }
            }
            assertThat(initialized).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
        assertThat(count("account_balance")).isEqualTo(3);
        assertThat(count("ledger_entry")).isEqualTo(6);
    }

    @Test
    void failingAlpacaWritesNothingAndTheNextRunSucceeds() {
        willThrow(new AlpacaUnavailableException("GET /v2/account timed out"))
                .given(alpaca)
                .getAccount();

        assertThatThrownBy(job::runOnce).isInstanceOf(AlpacaUnavailableException.class);
        assertThat(count("account_balance")).isZero();

        willReturn(account("100000")).given(alpaca).getAccount();
        assertThat(job.runOnce())
                .hasValueSatisfying(result -> assertThat(result.initialized()).isTrue());
    }

    @Test
    void emptyAccountStillMarksPlatformAsInitialized() {
        given(alpaca.getAccount()).willReturn(account("0"));
        given(alpaca.listPositions()).willReturn(List.of());

        job.runOnce();

        assertThat(platformBalances()).containsExactly(Map.entry("USD", BigDecimal.ZERO));
        assertThat(count("ledger_entry")).isZero();
        assertThat(job.runOnce())
                .hasValueSatisfying(result -> assertThat(result.initialized()).isFalse());
    }

    @Test
    void ledgerEntriesAreAppendOnly() {
        job.runOnce();

        assertThatThrownBy(() -> jdbc.update("UPDATE ledger_entry SET amount = 0"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM ledger_entry"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");
    }

    @Test
    void constraintsRefuseInvalidRows() {
        String audit = "now(), 'test', now(), 'test'";
        // Invariant 2: no negative balance.
        assertThatThrownBy(() -> jdbc.update("INSERT INTO account_balance (user_id, asset, available, frozen,"
                        + " created_at, created_by, updated_at, updated_by) VALUES ('u1', 'USD', -1, 0, " + audit
                        + ")"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("account_balance_non_negative");
        // A freeze cannot consume and release more than it froze; one freeze per order.
        jdbc.update("INSERT INTO balance_freeze (user_id, order_id, asset, amount, created_at, created_by, updated_at,"
                + " updated_by) VALUES ('u1', 42, 'USD', 10, " + audit + ")");
        assertThatThrownBy(
                        () -> jdbc.update("UPDATE balance_freeze SET consumed = 6, released = 5 WHERE order_id = 42"))
                .hasMessageContaining("balance_freeze_amounts_check");
        assertThatThrownBy(() -> jdbc.update("UPDATE balance_freeze SET status = 'DONE' WHERE order_id = 42"))
                .hasMessageContaining("balance_freeze_status_check");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO balance_freeze (user_id, order_id, asset, amount, created_at,"
                        + " created_by, updated_at, updated_by) VALUES ('u2', 42, 'BTC', 1, " + audit + ")"))
                .hasMessageContaining("balance_freeze_order_id_key");
        jdbc.execute("TRUNCATE balance_freeze");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO ledger_entry (tx_id, user_id, asset, account_type, amount,"
                        + " entry_type, created_at, created_by) VALUES (gen_random_uuid(), '0', 'USD', 'AVAILABLE', 1,"
                        + " 'GIFT', now(), 'test')"))
                .hasMessageContaining("ledger_entry_entry_type_check");
        // The other tables of design.md 6.1 exist.
        for (String table : List.of("reconcile_diff", "outbox", "audit_outbox", "consumed_event", "shedlock")) {
            assertThat(jdbc.queryForObject("SELECT to_regclass(?) IS NOT NULL", Boolean.class, table))
                    .as(table)
                    .isTrue();
        }
    }
}
