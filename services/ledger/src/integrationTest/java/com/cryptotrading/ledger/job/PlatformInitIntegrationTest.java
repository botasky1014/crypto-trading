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
import com.cryptotrading.ledger.AuditRecords;
import com.cryptotrading.ledger.LedgerTestInfrastructure;
import com.cryptotrading.ledger.model.dto.PlatformInitResult;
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
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * PLATFORM initialization (P4-T02) and the ledger tables against real PostgreSQL (Flyway V1) and Redis (the
 * Alpaca rate limiter), shared through {@link LedgerTestInfrastructure}. Alpaca's client is a mock holding alpaca-mock's default account: 100,000 USD, 0.5 BTC,
 * 5 ETH.
 */
@SpringBootTest
// Read while the config imports are resolved, before @DynamicPropertySource: switches off Nacos and Vault.
@TestPropertySource(locations = "classpath:no-nacos.properties")
class PlatformInitIntegrationTest {

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        LedgerTestInfrastructure.register(registry);
    }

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
        LedgerTestInfrastructure.truncate(jdbc);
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
        // Rows created by the system, then changed once by the posting.
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM account_balance WHERE created_by = 'system:ledger' AND version = 1",
                        Long.class))
                .isEqualTo(3);
        // One BalanceChanged per asset (P4-T03).
        assertThat(LedgerTestInfrastructure.events(jdbc))
                .extracting(event -> event.getAsset() + ":" + event.getEntryType() + ":" + event.getUserId())
                .containsExactly("BTC:BALANCE_INIT:0", "ETH:BALANCE_INIT:0", "USD:BALANCE_INIT:0");

        // A restart: nothing written again, Alpaca not even asked.
        Optional<PlatformInitResult> second = job.runOnce();

        assertThat(second)
                .hasValueSatisfying(result -> assertThat(result.initialized()).isFalse());
        assertThat(count("ledger_entry")).isEqualTo(6);
        assertThat(count("account_balance")).isEqualTo(3);
        verify(alpaca, times(1)).getAccount();
        // P6-T04: one BALANCE_INIT by the initialization, none for the restart.
        assertThat(AuditRecords.of(jdbc, "BALANCE", "0")).singleElement().satisfies(event -> {
            assertThat(event.getAction()).isEqualTo("BALANCE_INIT");
            assertThat(event.getResult()).isEqualTo("SUCCESS");
            assertThat(event.getActorType()).isEqualTo("SYSTEM");
            assertThat(event.getActorId()).isEqualTo("system:ledger-platform-init");
            assertThat(event.getReason()).isEqualTo("Alpaca account " + ACCOUNT_ID);
            assertThat(event.getBefore()).isNull();
            assertThat(event.getAfter()).contains("{\"asset\":\"BTC\",\"available\":\"0.5");
        });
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
