package com.cryptotrading.ledger.property;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.events.ledger.BalanceChanged;
import com.cryptotrading.ledger.LedgerApplication;
import com.cryptotrading.ledger.LedgerTestInfrastructure;
import com.cryptotrading.ledger.exception.LedgerErrorCode;
import com.cryptotrading.ledger.model.dto.Posting;
import com.cryptotrading.ledger.model.dto.PostingLeg;
import com.cryptotrading.ledger.model.dto.TradeSettlement;
import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.model.enums.EntryType;
import com.cryptotrading.ledger.model.enums.TradeSide;
import com.cryptotrading.ledger.service.LedgerService;
import com.cryptotrading.ledger.service.PostingService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.lifecycle.AfterContainer;
import net.jqwik.api.lifecycle.BeforeContainer;
import net.jqwik.api.statistics.Statistics;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Ledger invariants 1–3 (design.md 5.4.1) under random sequences of every operation (P4-T03), against the real
 * database: whatever succeeds or is refused, afterwards every posting sums to 0 per asset (1), no balance is negative
 * (2), every balance equals the sum of its entries (3); in addition the frozen balances equal what the freezes still
 * hold, and every balance change has its BalanceChanged event. jqwik has no Spring test support, so the class starts
 * one ledger itself.
 */
class LedgerInvariantsPropertyTest {

    static final List<String> USERS =
            List.of("0b1e8d7c-0000-4000-8000-00000000000a", "0b1e8d7c-0000-4000-8000-00000000000b", "0");
    static final List<String> ASSETS = List.of("USD", "BTC");

    /** Refusals that are legitimate outcomes of a random operation; any other error fails the property. */
    static final Set<LedgerErrorCode> EXPECTED_REFUSALS = Set.of(
            LedgerErrorCode.INSUFFICIENT_BALANCE,
            LedgerErrorCode.INSUFFICIENT_PLATFORM_FUNDS,
            LedgerErrorCode.FREEZE_CONFLICT,
            LedgerErrorCode.FREEZE_NOT_FOUND,
            LedgerErrorCode.FREEZE_NOT_USABLE);

    static @Nullable ConfigurableApplicationContext context;

    @BeforeContainer
    static void startLedger() {
        String[] args = LedgerTestInfrastructure.properties().entrySet().stream()
                .map(e -> "--" + e.getKey() + "=" + e.getValue())
                .toArray(String[]::new);
        context = new SpringApplicationBuilder(LedgerApplication.class)
                .web(WebApplicationType.NONE)
                .run(args);
    }

    @AfterContainer
    static void stopLedger() {
        if (context != null) {
            context.close();
        }
    }

    static <T> T bean(Class<T> type) {
        assertThat(context).isNotNull();
        return context.getBean(type);
    }

    // ---- operations ----

    sealed interface Op permits Allocate, Freeze, Unfreeze, Settle, ChargeFee, AdjustFee, Reclaim, Dust, Reconcile {
        void apply(LedgerService ledger, JdbcTemplate jdbc);
    }

    record Allocate(String user, BigDecimal amount) implements Op {
        public void apply(LedgerService ledger, JdbcTemplate jdbc) {
            ledger.allocate(user, amount, "TEST", "p");
        }
    }

    record Freeze(long order, String user, String asset, BigDecimal amount) implements Op {
        public void apply(LedgerService ledger, JdbcTemplate jdbc) {
            ledger.freeze(order, user, asset, amount);
        }
    }

    record Unfreeze(long order) implements Op {
        public void apply(LedgerService ledger, JdbcTemplate jdbc) {
            ledger.unfreeze(order);
        }
    }

    /** A fill of whatever the order froze: USD frozen means a buy of BTC, BTC frozen a sell. */
    record Settle(long order, BigDecimal qty, BigDecimal price) implements Op {
        public void apply(LedgerService ledger, JdbcTemplate jdbc) {
            List<Map<String, Object>> freeze =
                    jdbc.queryForList("SELECT user_id, asset FROM balance_freeze WHERE order_id = ?", order);
            String user = freeze.isEmpty()
                    ? USERS.getFirst()
                    : (String) freeze.getFirst().get("user_id");
            TradeSide side =
                    !freeze.isEmpty() && "BTC".equals(freeze.getFirst().get("asset")) ? TradeSide.SELL : TradeSide.BUY;
            ledger.settleTrade(new TradeSettlement(order, user, side, "BTC", "USD", qty, price));
        }
    }

    record ChargeFee(long order, String user, String asset, BigDecimal fee) implements Op {
        public void apply(LedgerService ledger, JdbcTemplate jdbc) {
            ledger.chargeFee(order, user, asset, fee);
        }
    }

    record AdjustFee(@Nullable String user, String asset, BigDecimal refund) implements Op {
        public void apply(LedgerService ledger, JdbcTemplate jdbc) {
            ledger.adjustFee(user, asset, refund, "TEST", "f");
        }
    }

    record Reclaim(String user) implements Op {
        public void apply(LedgerService ledger, JdbcTemplate jdbc) {
            ledger.reclaim(user, "TEST", "r");
        }
    }

    record Dust(String user, String asset, BigDecimal amount) implements Op {
        public void apply(LedgerService ledger, JdbcTemplate jdbc) {
            ledger.dust(user, asset, amount, "TEST", "d");
        }
    }

    record Reconcile(String asset, BigDecimal diff) implements Op {
        public void apply(LedgerService ledger, JdbcTemplate jdbc) {
            ledger.reconcileAdjust(asset, diff, 1);
        }
    }

    // ---- generators ----

    static Arbitrary<String> users() {
        return Arbitraries.of(USERS.subList(0, 2));
    }

    static Arbitrary<String> assets() {
        return Arbitraries.of(ASSETS);
    }

    static Arbitrary<Long> orders() {
        return Arbitraries.longs().between(1, 6);
    }

    static Arbitrary<BigDecimal> amounts(String min, String max, int scale) {
        return Arbitraries.bigDecimals()
                .between(new BigDecimal(min), new BigDecimal(max))
                .ofScale(scale);
    }

    /** Mostly USD-sized amounts (a BTC freeze of that size is refused, which is a case too), sometimes BTC-sized. */
    static Arbitrary<BigDecimal> freezeAmounts() {
        return Arbitraries.frequencyOf(
                net.jqwik.api.Tuple.of(3, amounts("1", "500", 2)),
                net.jqwik.api.Tuple.of(2, amounts("0.00000001", "0.02", 8)));
    }

    static Arbitrary<BigDecimal> nonZero(String max, int scale) {
        return amounts("-" + max, max, scale).filter(value -> value.signum() != 0);
    }

    @Provide
    Arbitrary<List<Op>> operations() {
        Arbitrary<Op> op = Arbitraries.frequencyOf(
                net.jqwik.api.Tuple.of(
                        4,
                        Combinators.combine(users(), amounts("100", "3000", 2)).as(Allocate::new)),
                net.jqwik.api.Tuple.of(
                        5,
                        Combinators.combine(orders(), users(), assets(), freezeAmounts())
                                .as(Freeze::new)),
                // An unfreeze only succeeds when its order still has a freeze; at weight 2 it succeeded as few as 8
                // times in 150 tries (seed -7125381676002854002), under the coverage check's 10.
                net.jqwik.api.Tuple.of(4, orders().map(Unfreeze::new)),
                net.jqwik.api.Tuple.of(
                        5,
                        Combinators.combine(orders(), amounts("0.00000001", "0.05", 8), amounts("100", "60000", 2))
                                .as(Settle::new)),
                net.jqwik.api.Tuple.of(
                        2,
                        Combinators.combine(orders(), users(), assets(), amounts("0.00000001", "5", 8))
                                .as(ChargeFee::new)),
                net.jqwik.api.Tuple.of(
                        2,
                        Combinators.combine(users().injectNull(0.3), assets(), nonZero("1", 8))
                                .as(AdjustFee::new)),
                net.jqwik.api.Tuple.of(1, users().map(Reclaim::new)),
                net.jqwik.api.Tuple.of(
                        2,
                        Combinators.combine(users(), assets(), amounts("0.00000001", "2", 8))
                                .as(Dust::new)),
                net.jqwik.api.Tuple.of(
                        1, Combinators.combine(assets(), nonZero("100", 8)).as(Reconcile::new)));
        return op.list().ofMinSize(10).ofMaxSize(60);
    }

    // ---- the property ----

    @Property(tries = 150)
    void invariantsHoldAfterAnySequenceOfOperations(@ForAll("operations") List<Op> operations) {
        JdbcTemplate jdbc = bean(JdbcTemplate.class);
        LedgerService ledger = bean(LedgerService.class);
        LedgerTestInfrastructure.truncate(jdbc);
        bean(PostingService.class)
                .post(new Posting(
                        EntryType.BALANCE_INIT,
                        "ALPACA_ACCOUNT",
                        "test",
                        List.of(
                                new PostingLeg("0", "USD", AccountType.AVAILABLE, new BigDecimal("10000")),
                                new PostingLeg("0", "USD", AccountType.EXTERNAL, new BigDecimal("-10000")),
                                new PostingLeg("0", "BTC", AccountType.AVAILABLE, new BigDecimal("1")),
                                new PostingLeg("0", "BTC", AccountType.EXTERNAL, new BigDecimal("-1")))));

        for (Op op : operations) {
            String name = op.getClass().getSimpleName();
            try {
                op.apply(ledger, jdbc);
                Statistics.label("succeeded").collect(name);
            } catch (BusinessException e) {
                assertThat(EXPECTED_REFUSALS)
                        .as(op + " failed with " + e.getErrorCode())
                        .contains((LedgerErrorCode) e.getErrorCode());
                Statistics.label("refused").collect(name);
            }
        }

        assertInvariants(jdbc);
        // Every operation type must also have succeeded somewhere among the tries, not only been refused.
        Statistics.label("succeeded").coverage(coverage -> {
            for (String type : List.of(
                    "Allocate",
                    "Freeze",
                    "Unfreeze",
                    "Settle",
                    "ChargeFee",
                    "AdjustFee",
                    "Reclaim",
                    "Dust",
                    "Reconcile")) {
                coverage.check(type).count(count -> count >= 10);
            }
        });
    }

    static void assertInvariants(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForList(
                        "SELECT tx_id::text || ':' || asset FROM ledger_entry GROUP BY tx_id, asset"
                                + " HAVING sum(amount) <> 0",
                        String.class))
                .as("invariant 1: every posting sums to 0 per asset")
                .isEmpty();
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM account_balance WHERE available < 0 OR frozen < 0", Long.class))
                .as("invariant 2: no negative balance")
                .isZero();
        assertThat(jdbc.queryForList("""
                        SELECT b.user_id || ':' || b.asset FROM account_balance b
                        LEFT JOIN ledger_entry e ON e.user_id = b.user_id AND e.asset = b.asset
                        GROUP BY b.user_id, b.asset, b.available, b.frozen
                        HAVING b.available <> coalesce(sum(e.amount) FILTER (WHERE e.account_type = 'AVAILABLE'), 0)
                            OR b.frozen <> coalesce(sum(e.amount) FILTER (WHERE e.account_type = 'FROZEN'), 0)
                        """, String.class))
                .as("invariant 3: balances equal their AVAILABLE and FROZEN entries")
                .isEmpty();
        assertThat(jdbc.queryForList("""
                        SELECT b.user_id || ':' || b.asset FROM account_balance b
                        LEFT JOIN balance_freeze f ON f.user_id = b.user_id AND f.asset = b.asset
                        GROUP BY b.user_id, b.asset, b.frozen
                        HAVING b.frozen <> coalesce(sum(f.amount - f.consumed - f.released), 0)
                        """, String.class))
                .as("frozen balances equal what the freezes still hold")
                .isEmpty();
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM balance_freeze WHERE (status = 'CLOSED')"
                                + " <> (consumed + released = amount)",
                        Long.class))
                .as("a freeze is closed exactly when nothing is left")
                .isZero();
        List<BalanceChanged> events = LedgerTestInfrastructure.events(jdbc);
        jdbc.query("SELECT user_id, asset, available, frozen, version FROM account_balance", rs -> {
            String user = rs.getString("user_id");
            String asset = rs.getString("asset");
            List<BalanceChanged> mine = events.stream()
                    .filter(e -> e.getUserId().equals(user) && e.getAsset().equals(asset))
                    .toList();
            assertThat(mine)
                    .as("one BalanceChanged per change of " + user + ":" + asset)
                    .hasSize((int) rs.getLong("version"));
            if (!mine.isEmpty()) {
                assertThat(mine.getLast().getAvailable()).isEqualByComparingTo(rs.getBigDecimal("available"));
                assertThat(mine.getLast().getFrozen()).isEqualByComparingTo(rs.getBigDecimal("frozen"));
            }
        });
    }
}
