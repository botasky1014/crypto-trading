package com.cryptotrading.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.events.ledger.BalanceChanged;
import com.cryptotrading.ledger.LedgerTestInfrastructure;
import com.cryptotrading.ledger.exception.LedgerErrorCode;
import com.cryptotrading.ledger.model.dto.FreezeResult;
import com.cryptotrading.ledger.model.dto.Posting;
import com.cryptotrading.ledger.model.dto.PostingLeg;
import com.cryptotrading.ledger.model.dto.TradeSettlement;
import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.model.enums.EntryType;
import com.cryptotrading.ledger.model.enums.TradeSide;
import com.cryptotrading.ledger.service.LedgerService;
import com.cryptotrading.ledger.service.PostingService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.assertj.core.api.ThrowingConsumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Every ledger operation (P4-T03) against real PostgreSQL: balances, entries, freezes, BalanceChanged events in the
 * outbox, the refused cases (nothing written), and 50 concurrent freezes of one user.
 */
@SpringBootTest
// Read while the config imports are resolved, before @DynamicPropertySource: switches off Nacos and Vault.
@TestPropertySource(locations = "classpath:no-nacos.properties")
class LedgerServiceIntegrationTest {

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        LedgerTestInfrastructure.register(registry);
    }

    // Same bean overrides as PlatformInitIntegrationTest, so both share one application context.
    @MockitoBean
    AlpacaTradingApi alpaca;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @Autowired
    LedgerService ledger;

    @Autowired
    PostingService postings;

    @Autowired
    JdbcTemplate jdbc;

    static final String ALICE = "6f1c2a7e-0000-4000-8000-000000000001";
    static final String BOB = "6f1c2a7e-0000-4000-8000-000000000002";

    @BeforeEach
    void platformWithFunds() {
        LedgerTestInfrastructure.truncate(jdbc);
        // PLATFORM's opening balance, as P4-T02 writes it.
        postings.post(new Posting(
                EntryType.BALANCE_INIT,
                "ALPACA_ACCOUNT",
                "test",
                List.of(
                        new PostingLeg("0", "USD", AccountType.AVAILABLE, new BigDecimal("100000")),
                        new PostingLeg("0", "USD", AccountType.EXTERNAL, new BigDecimal("-100000")),
                        new PostingLeg("0", "BTC", AccountType.AVAILABLE, new BigDecimal("0.5")),
                        new PostingLeg("0", "BTC", AccountType.EXTERNAL, new BigDecimal("-0.5")))));
    }

    private BigDecimal available(String userId, String asset) {
        return balance(userId, asset, "available");
    }

    private BigDecimal frozen(String userId, String asset) {
        return balance(userId, asset, "frozen");
    }

    private BigDecimal balance(String userId, String asset, String column) {
        List<BigDecimal> values = jdbc.queryForList(
                "SELECT " + column + " FROM account_balance WHERE user_id = ? AND asset = ?",
                BigDecimal.class,
                userId,
                asset);
        return values.isEmpty() ? BigDecimal.ZERO : values.getFirst().stripTrailingZeros();
    }

    private long count(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }

    private static ThrowingConsumer<Throwable> code(LedgerErrorCode code) {
        return error -> assertThat(((BusinessException) error).getErrorCode()).isEqualTo(code);
    }

    /** Fails the test if the ledger now breaks invariant 1 or 3, or a balance differs from its last event. */
    private void assertConsistent() {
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
        List<BalanceChanged> events = LedgerTestInfrastructure.events(jdbc);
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

    @Test
    void allocateMovesUsdFromPlatformAndPublishesBothBalances() {
        var result = ledger.allocate(ALICE, new BigDecimal("1000"), "PROVISION", ALICE);

        assertThat(available("0", "USD")).isEqualByComparingTo("99000");
        assertThat(available(ALICE, "USD")).isEqualByComparingTo("1000");
        List<BalanceChanged> events = LedgerTestInfrastructure.events(jdbc).stream()
                .filter(e -> e.getEntryType().equals("ALLOCATE"))
                .toList();
        assertThat(events).hasSize(2);
        BalanceChanged alice = events.stream()
                .filter(e -> e.getUserId().equals(ALICE))
                .findFirst()
                .orElseThrow();
        assertThat(alice.getAvailableDelta()).isEqualByComparingTo("1000");
        assertThat(alice.getFrozenDelta()).isEqualByComparingTo("0");
        assertThat(alice.getTxId()).isEqualTo(result.txId());
        assertThat(alice.getRefType()).isEqualTo("PROVISION");
        assertThat(alice.getProducer()).isEqualTo("ledger");
        assertThat(jdbc.queryForObject(
                        "SELECT msg_key FROM outbox WHERE id = (SELECT max(id) FROM outbox)", String.class))
                .isIn(ALICE, "0");
        assertConsistent();
    }

    @Test
    void unbalancedOrInvalidPostingsAreRefusedAndWriteNothing() {
        long entries = count("SELECT count(*) FROM ledger_entry");

        assertThatThrownBy(() -> postings.post(new Posting(
                        EntryType.ALLOCATE,
                        null,
                        null,
                        List.of(
                                new PostingLeg("0", "USD", AccountType.AVAILABLE, new BigDecimal("-10")),
                                new PostingLeg(ALICE, "USD", AccountType.AVAILABLE, new BigDecimal("9.99"))))))
                .satisfies(code(LedgerErrorCode.UNBALANCED_POSTING));
        assertThatThrownBy(() -> postings.post(new Posting(
                        EntryType.ALLOCATE,
                        null,
                        null,
                        List.of(
                                new PostingLeg("0", "USD", AccountType.AVAILABLE, new BigDecimal("-1E-19")),
                                new PostingLeg(ALICE, "USD", AccountType.AVAILABLE, new BigDecimal("1E-19"))))))
                .satisfies(code(LedgerErrorCode.INVALID_AMOUNT));
        // Balanced per asset, not across assets.
        assertThatThrownBy(() -> postings.post(new Posting(
                        EntryType.TRADE,
                        null,
                        null,
                        List.of(
                                new PostingLeg(ALICE, "USD", AccountType.AVAILABLE, new BigDecimal("1")),
                                new PostingLeg(ALICE, "BTC", AccountType.AVAILABLE, new BigDecimal("-1"))))))
                .satisfies(code(LedgerErrorCode.UNBALANCED_POSTING));

        assertThat(count("SELECT count(*) FROM ledger_entry")).isEqualTo(entries);
        assertThat(available(ALICE, "USD")).isZero();
    }

    @Test
    void shortBalancesFailWithTheirCodeAndRollBack() {
        assertThatThrownBy(() -> ledger.allocate(ALICE, new BigDecimal("100000.01"), "PROVISION", ALICE))
                .satisfies(code(LedgerErrorCode.INSUFFICIENT_PLATFORM_FUNDS));
        ledger.allocate(ALICE, new BigDecimal("100"), "PROVISION", ALICE);
        assertThatThrownBy(() -> ledger.freeze(1, ALICE, "USD", new BigDecimal("100.000001")))
                .satisfies(code(LedgerErrorCode.INSUFFICIENT_BALANCE));

        // The failed freeze left neither a freeze row nor entries.
        assertThat(count("SELECT count(*) FROM balance_freeze")).isZero();
        assertThat(count("SELECT count(*) FROM ledger_entry WHERE entry_type = 'FREEZE'"))
                .isZero();
        assertThat(available(ALICE, "USD")).isEqualByComparingTo("100");
        assertConsistent();
    }

    @Test
    void freezeIsIdempotentPerOrderAndConflictsWithOtherParameters() {
        ledger.allocate(ALICE, new BigDecimal("1000"), "PROVISION", ALICE);

        FreezeResult first = ledger.freeze(7, ALICE, "USD", new BigDecimal("250.5"));
        FreezeResult retry = ledger.freeze(7, ALICE, "USD", new BigDecimal("250.50"));

        assertThat(first.created()).isTrue();
        assertThat(retry.created()).isFalse();
        assertThat(available(ALICE, "USD")).isEqualByComparingTo("749.5");
        assertThat(frozen(ALICE, "USD")).isEqualByComparingTo("250.5");
        assertThatThrownBy(() -> ledger.freeze(7, ALICE, "USD", new BigDecimal("1")))
                .satisfies(code(LedgerErrorCode.FREEZE_CONFLICT));
        assertThatThrownBy(() -> ledger.freeze(7, BOB, "USD", new BigDecimal("250.5")))
                .satisfies(code(LedgerErrorCode.FREEZE_CONFLICT));
        assertConsistent();
    }

    @Test
    void buyIsSettledFromTheFreezeAndTheRestIsReleased() {
        ledger.allocate(ALICE, new BigDecimal("1000"), "PROVISION", ALICE);
        ledger.freeze(1, ALICE, "USD", new BigDecimal("501.25"));

        // Two fills: 0.004 BTC at 50000 and 0.005 at 50100 = 200 + 250.5 USD.
        ledger.settleTrade(new TradeSettlement(
                1, ALICE, TradeSide.BUY, "BTC", "USD", new BigDecimal("0.004"), new BigDecimal("50000")));
        ledger.settleTrade(new TradeSettlement(
                1, ALICE, TradeSide.BUY, "BTC", "USD", new BigDecimal("0.005"), new BigDecimal("50100")));
        ledger.chargeFee(1, ALICE, "BTC", new BigDecimal("0.0000225"));

        assertThat(frozen(ALICE, "USD")).isEqualByComparingTo("50.75");
        assertThat(available(ALICE, "BTC")).isEqualByComparingTo("0.0089775");
        assertThat(jdbc.queryForObject(
                        "SELECT amount FROM ledger_entry WHERE account_type = 'FEE' AND user_id = '0'",
                        BigDecimal.class))
                .isEqualByComparingTo("0.0000225");

        assertThat(ledger.unfreeze(1)).isPresent();
        assertThat(ledger.unfreeze(1)).as("already closed").isEmpty();

        assertThat(frozen(ALICE, "USD")).isZero();
        assertThat(available(ALICE, "USD")).isEqualByComparingTo("549.5");
        assertThat(jdbc.queryForObject(
                        "SELECT status || ':' || consumed::numeric(20,2) || ':' || released::numeric(20,2)"
                                + " FROM balance_freeze WHERE order_id = 1",
                        String.class))
                .isEqualTo("CLOSED:450.50:50.75");
        // The counterpart of a trade is EXTERNAL of the same user.
        assertThat(jdbc.queryForList(
                        "SELECT asset || ':' || amount::numeric(20,4) FROM ledger_entry"
                                + " WHERE entry_type = 'TRADE' AND account_type = 'EXTERNAL' AND user_id = ?"
                                + " ORDER BY id",
                        String.class,
                        ALICE))
                .containsExactly("USD:200.0000", "BTC:-0.0040", "USD:250.5000", "BTC:-0.0050");
        assertConsistent();
    }

    @Test
    void buyCostingMoreThanItsFreezeTakesTheRestFromAvailable() {
        ledger.allocate(ALICE, new BigDecimal("1000"), "PROVISION", ALICE);
        ledger.freeze(2, ALICE, "USD", new BigDecimal("100"));

        ledger.settleTrade(new TradeSettlement(
                2, ALICE, TradeSide.BUY, "BTC", "USD", new BigDecimal("0.002"), new BigDecimal("51000")));

        assertThat(frozen(ALICE, "USD")).isZero();
        assertThat(available(ALICE, "USD")).isEqualByComparingTo("898");
        assertThat(jdbc.queryForObject("SELECT status FROM balance_freeze WHERE order_id = 2", String.class))
                .isEqualTo("CLOSED");
        // Short on both: refused, nothing changes.
        ledger.freeze(3, ALICE, "USD", new BigDecimal("800"));
        assertThatThrownBy(() -> ledger.settleTrade(new TradeSettlement(
                        3, ALICE, TradeSide.BUY, "BTC", "USD", new BigDecimal("0.02"), new BigDecimal("50000"))))
                .satisfies(code(LedgerErrorCode.INSUFFICIENT_BALANCE));
        assertThat(frozen(ALICE, "USD")).isEqualByComparingTo("800");
        assertConsistent();
    }

    @Test
    void sellSpendsTheFrozenBaseAndCreditsTheQuote() {
        ledger.dust("0", "BTC", new BigDecimal("0.1"), "TEST", "seed");
        ledger.reclaim("0", "TEST", "noop");
        ledger.allocate(ALICE, new BigDecimal("10"), "PROVISION", ALICE);
        // Give Alice BTC through a buy, then sell part of it.
        ledger.freeze(4, ALICE, "USD", new BigDecimal("10"));
        ledger.settleTrade(new TradeSettlement(
                4, ALICE, TradeSide.BUY, "BTC", "USD", new BigDecimal("0.0002"), new BigDecimal("50000")));
        ledger.freeze(5, ALICE, "BTC", new BigDecimal("0.00015"));

        ledger.settleTrade(new TradeSettlement(
                5, ALICE, TradeSide.SELL, "BTC", "USD", new BigDecimal("0.0001"), new BigDecimal("52000.5")));

        assertThat(frozen(ALICE, "BTC")).isEqualByComparingTo("0.00005");
        assertThat(available(ALICE, "BTC")).isEqualByComparingTo("0.00005");
        assertThat(available(ALICE, "USD")).isEqualByComparingTo("5.20005");
        assertThatThrownBy(() -> ledger.settleTrade(new TradeSettlement(
                        5, ALICE, TradeSide.BUY, "BTC", "USD", new BigDecimal("0.0001"), new BigDecimal("1"))))
                .satisfies(code(LedgerErrorCode.FREEZE_NOT_USABLE));
        assertThatThrownBy(() -> ledger.unfreeze(99)).satisfies(code(LedgerErrorCode.FREEZE_NOT_FOUND));
        assertConsistent();
    }

    @Test
    void feeAdjustmentReclaimDustAndReconcile() {
        ledger.allocate(ALICE, new BigDecimal("1000"), "PROVISION", ALICE);
        ledger.chargeFee(9, ALICE, "USD", new BigDecimal("2.5"));
        ledger.adjustFee(ALICE, "USD", new BigDecimal("0.5"), "ORDER", "9");
        // A difference that matches no order goes to PLATFORM.
        ledger.adjustFee(null, "USD", new BigDecimal("-0.25"), "ACTIVITY", "cfee-1");
        assertThat(available(ALICE, "USD")).isEqualByComparingTo("998");
        assertThat(available("0", "USD")).isEqualByComparingTo("98999.75");

        ledger.freeze(10, ALICE, "USD", new BigDecimal("8"));
        ledger.dust(ALICE, "USD", new BigDecimal("0.000001"), "RESET", "r1");
        assertThat(ledger.reclaim(ALICE, "RESET", "r1")).isPresent();
        assertThat(ledger.reclaim(ALICE, "RESET", "r1")).as("nothing left").isEmpty();
        // Reclaim takes only the available balance; frozen money waits for its order.
        assertThat(available(ALICE, "USD")).isZero();
        assertThat(frozen(ALICE, "USD")).isEqualByComparingTo("8");
        assertThat(available("0", "USD")).isEqualByComparingTo("99989.75");

        ledger.reconcileAdjust("USD", new BigDecimal("-0.75"), 1);
        assertThat(available("0", "USD")).isEqualByComparingTo("99989");
        assertThatThrownBy(() -> ledger.reconcileAdjust("BTC", new BigDecimal("-1"), 2))
                .satisfies(code(LedgerErrorCode.INSUFFICIENT_PLATFORM_FUNDS));
        assertConsistent();
    }

    @Test
    void fiftyConcurrentFreezesOfOneUserNeverOverspend() throws Exception {
        ledger.allocate(ALICE, new BigDecimal("1000"), "PROVISION", ALICE);
        int threads = 50;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        List<Future<Boolean>> results = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                long orderId = 1000 + i;
                Callable<Boolean> freeze = () -> {
                    start.await();
                    try {
                        ledger.freeze(orderId, ALICE, "USD", new BigDecimal("30"));
                        return true;
                    } catch (BusinessException e) {
                        assertThat(e.getErrorCode()).isEqualTo(LedgerErrorCode.INSUFFICIENT_BALANCE);
                        return false;
                    }
                };
                results.add(executor.submit(freeze));
            }
            start.countDown();
            int succeeded = 0;
            for (Future<Boolean> result : results) {
                if (result.get()) {
                    succeeded++;
                }
            }
            // 1000 / 30: exactly 33 fit; only a real shortage refuses a freeze.
            assertThat(succeeded).isEqualTo(33);
        } finally {
            executor.shutdownNow();
        }
        assertThat(frozen(ALICE, "USD")).isEqualByComparingTo("990");
        assertThat(available(ALICE, "USD")).isEqualByComparingTo("10");
        assertThat(count("SELECT count(*) FROM balance_freeze")).isEqualTo(33);
        assertThat(count("SELECT count(*) FROM account_balance WHERE available < 0 OR frozen < 0"))
                .isZero();
        assertConsistent();
    }

    @Test
    void crossingTransfersBetweenUsersDoNotDeadlock() throws Exception {
        ledger.allocate(ALICE, new BigDecimal("500"), "PROVISION", ALICE);
        ledger.allocate(BOB, new BigDecimal("500"), "PROVISION", BOB);
        int threads = 40;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        List<Future<?>> results = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                int n = i;
                results.add(executor.submit(() -> {
                    start.await();
                    // Locks PLATFORM and a user in both directions at once.
                    switch (n % 3) {
                        case 0 -> ledger.allocate(n % 2 == 0 ? ALICE : BOB, BigDecimal.ONE, "TEST", "a" + n);
                        case 1 -> ledger.dust(n % 2 == 0 ? ALICE : BOB, "USD", BigDecimal.ONE, "TEST", "d" + n);
                        default -> ledger.reclaim(n % 2 == 0 ? BOB : ALICE, "TEST", "r" + n);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> result : results) {
                try {
                    result.get();
                } catch (ExecutionException e) {
                    // A dust after a reclaim may find nothing left; a deadlock would be a different error.
                    assertThat(e.getCause())
                            .isInstanceOf(BusinessException.class)
                            .satisfies(code(LedgerErrorCode.INSUFFICIENT_BALANCE));
                }
            }
        } finally {
            executor.shutdownNow();
        }
        // Money only moved between PLATFORM and the users.
        assertThat(jdbc.queryForObject(
                        "SELECT sum(available + frozen) FROM account_balance WHERE asset = 'USD'", BigDecimal.class))
                .isEqualByComparingTo("100000");
        assertConsistent();
    }
}
