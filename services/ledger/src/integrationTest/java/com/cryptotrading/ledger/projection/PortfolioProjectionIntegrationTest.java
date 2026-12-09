package com.cryptotrading.ledger.projection;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.events.ledger.BalanceChanged;
import com.cryptotrading.ledger.LedgerTestInfrastructure;
import com.cryptotrading.ledger.OrderEvents;
import com.cryptotrading.ledger.listener.OrderEventsListener;
import com.cryptotrading.ledger.model.dto.Posting;
import com.cryptotrading.ledger.model.dto.PostingLeg;
import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.model.enums.EntryType;
import com.cryptotrading.ledger.projection.job.EquitySnapshotJob;
import com.cryptotrading.ledger.projection.listener.LedgerEventsProjectionListener;
import com.cryptotrading.ledger.projection.model.dto.EquityCurveResponse;
import com.cryptotrading.ledger.projection.model.dto.PortfolioResponse;
import com.cryptotrading.ledger.projection.model.dto.PositionView;
import com.cryptotrading.ledger.projection.service.PortfolioProjectionService;
import com.cryptotrading.ledger.projection.service.PortfolioQueryService;
import com.cryptotrading.ledger.service.LedgerService;
import com.cryptotrading.ledger.service.PostingService;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Portfolio read model (design.md 5.4.7, P7-T01) against real PostgreSQL and Redis: the ledger's own postings of two
 * buys and a sell (with Alpaca's estimated fees) go through the outbox's BalanceChanged events into the projection;
 * average cost and realized profit match a manual calculation, repeated events change nothing, a rebuild from
 * ledger_entry gives the same rows, and the API values the holdings at {@code md:last}.
 */
@SpringBootTest
@TestPropertySource(locations = "classpath:no-nacos.properties")
class PortfolioProjectionIntegrationTest {

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        LedgerTestInfrastructure.register(registry);
    }

    // Same bean overrides as the other ledger tests, so they share one application context.
    @MockitoBean
    AlpacaTradingApi alpaca;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @Autowired
    OrderEventsListener orderEvents;

    @Autowired
    LedgerEventsProjectionListener projectionListener;

    @Autowired
    PortfolioProjectionService projection;

    @Autowired
    PortfolioQueryService queries;

    @Autowired
    EquitySnapshotJob snapshotJob;

    @Autowired
    LedgerService ledger;

    @Autowired
    PostingService postings;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    JdbcTemplate jdbc;

    static final String ALICE = "a11ce000-0000-4000-8000-000000000071";

    @BeforeEach
    void aliceTrades() {
        LedgerTestInfrastructure.truncate(jdbc);
        redis.delete(List.of("md:last:BTC/USD", "pf:summary:" + ALICE));
        postings.post(new Posting(
                EntryType.BALANCE_INIT,
                "ALPACA_ACCOUNT",
                "test",
                List.of(
                        new PostingLeg("0", "USD", AccountType.AVAILABLE, new BigDecimal("100000")),
                        new PostingLeg("0", "USD", AccountType.EXTERNAL, new BigDecimal("-100000")))));
        ledger.allocate(ALICE, new BigDecimal("10000"), "PROVISION", ALICE);
        // Buy 0.01 at 50,000 and 0.01 at 60,000; sell 0.015 at 70,000.
        ledger.freeze(1, ALICE, "USD", new BigDecimal("501.25"));
        orderEvents.onOrderEvent(OrderEvents.fill(1, ALICE, "BUY", "FILLED", "0.01", "50000", "0.01"));
        ledger.freeze(2, ALICE, "USD", new BigDecimal("601.5"));
        orderEvents.onOrderEvent(OrderEvents.fill(2, ALICE, "BUY", "FILLED", "0.01", "60000", "0.01"));
        ledger.freeze(3, ALICE, "BTC", new BigDecimal("0.015"));
        orderEvents.onOrderEvent(OrderEvents.fill(3, ALICE, "SELL", "FILLED", "0.015", "70000", "0.015"));
    }

    @Test
    void costAndProfitMatchAManualCalculation() {
        replayEvents();

        BigDecimal btcFees = fees("BTC");
        BigDecimal usdFee = fees("USD");
        // Bought 0.02 BTC for 1,100 USD; the BTC fees lower the quantity, not the cost.
        BigDecimal bought = new BigDecimal("0.02").subtract(btcFees);
        BigDecimal soldCost = new BigDecimal("1100")
                .multiply(new BigDecimal("0.015"))
                .divide(bought, MathContext.DECIMAL128)
                .setScale(18, RoundingMode.DOWN);
        BigDecimal realized = new BigDecimal("1050").subtract(soldCost).subtract(usdFee);

        Map<String, Object> btc = position("BTC");
        assertThat((BigDecimal) btc.get("qty")).isEqualByComparingTo(bought.subtract(new BigDecimal("0.015")));
        assertThat((BigDecimal) btc.get("cost")).isEqualByComparingTo(new BigDecimal("1100").subtract(soldCost));
        assertThat((BigDecimal) position("USD").get("qty")).isEqualByComparingTo(balance("USD"));
        assertThat((BigDecimal) btc.get("qty")).isEqualByComparingTo(balance("BTC"));
        assertThat(realizedToday()).isEqualByComparingTo(realized);
        // 1050 − 827.07 − 2.63
        assertThat(realized).isBetween(new BigDecimal("220"), new BigDecimal("221"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM position_pending_leg", Long.class))
                .isZero();
    }

    @Test
    void repeatedEventsChangeNothing() {
        replayEvents();
        List<Map<String, Object>> once = readModel();

        replayEvents();

        assertThat(readModel()).isEqualTo(once);
    }

    @Test
    void aRebuildFromTheLedgerGivesTheSameReadModel() {
        replayEvents();
        List<Map<String, Object>> fromEvents = readModel();

        var result = projection.rebuild();

        assertThat(readModel()).isEqualTo(fromEvents);
        // USD: allocate, 2 freezes, 2 trades, 2 unfreezes (the buffers), the sell's proceeds and its fee.
        assertThat(result.positions()).isEqualTo(2);
        assertThat(result.events())
                .isEqualTo(LedgerTestInfrastructure.events(jdbc).stream()
                        .filter(e -> e.getUserId().equals(ALICE))
                        .count());
    }

    @Test
    void theApiValuesHoldingsAtTheLastPrice() {
        replayEvents();
        redis.opsForHash().put("md:last:BTC/USD", "price", "80000");

        PortfolioResponse portfolio = queries.portfolio(ALICE);

        BigDecimal btcQty = balance("BTC");
        BigDecimal usd = balance("USD");
        BigDecimal btcValue = btcQty.multiply(new BigDecimal("80000"));
        assertThat(portfolio.equity()).isEqualByComparingTo(usd.add(btcValue));
        PositionView btc = portfolio.positions().stream()
                .filter(p -> p.asset().equals("BTC"))
                .findFirst()
                .orElseThrow();
        assertThat(btc.value()).isEqualByComparingTo(btcValue);
        assertThat(btc.unrealizedPnl()).isEqualByComparingTo(btcValue.subtract(btc.cost()));
        assertThat(portfolio.unrealizedPnl()).isEqualByComparingTo(btc.unrealizedPnl());
        assertThat(portfolio.realizedPnlToday()).isEqualByComparingTo(realizedToday());
        assertThat(portfolio.positions()).extracting(PositionView::asset).containsExactly("BTC", "USD");

        Map<Object, Object> summary = redis.opsForHash().entries("pf:summary:" + ALICE);
        assertThat(new BigDecimal((String) summary.get("equity"))).isEqualByComparingTo(portfolio.equity());
        assertThat(new BigDecimal((String) summary.get("realizedPnlToday"))).isEqualByComparingTo(realizedToday());
        assertThat(new BigDecimal((String) summary.get("share:BTC"))).isEqualByComparingTo(btc.share());
        assertThat(redis.getExpire("pf:summary:" + ALICE)).isBetween(1L, 10L);

        // A new balance change drops the summary.
        ledger.freeze(4, ALICE, "USD", BigDecimal.ONE);
        replayEvents();
        assertThat(redis.hasKey("pf:summary:" + ALICE)).isFalse();
    }

    @Test
    void theSummaryForRiskCarriesTheInitialFunds() {
        replayEvents();
        redis.opsForHash().put("md:last:BTC/USD", "price", "80000");

        var summary = queries.summary(ALICE);

        assertThat(summary.initialFunds()).isEqualByComparingTo("10000");
        assertThat(summary.equity())
                .isEqualByComparingTo(queries.portfolio(ALICE).equity());
        assertThat(summary.realizedPnlToday()).isEqualByComparingTo(realizedToday());
        assertThat(summary.day()).isEqualTo(LocalDate.now(ZoneOffset.UTC));
        assertThat(summary.assetValues()).containsOnlyKeys("BTC", "USD");
        assertThat(new BigDecimal((String) redis.opsForHash().get("pf:summary:" + ALICE, "initialFunds")))
                .isEqualByComparingTo("10000");

        // The rebuild gives the same.
        projection.rebuild();
        assertThat(queries.summary(ALICE).initialFunds()).isEqualByComparingTo("10000");
    }

    @Test
    void theHourlySnapshotIsTakenOncePerHour() {
        replayEvents();
        redis.opsForHash().put("md:last:BTC/USD", "price", "80000");

        assertThat(snapshotJob.run()).isEqualTo(1);
        jdbc.update("UPDATE shedlock SET lock_until = locked_at");
        assertThat(snapshotJob.run()).isZero();

        EquityCurveResponse curve = queries.equity(ALICE, "1d");
        assertThat(curve.points()).hasSize(1);
        assertThat(curve.points().getFirst().equity())
                .isEqualByComparingTo(queries.portfolio(ALICE).equity());
        assertThat(curve.current().equity())
                .isEqualByComparingTo(curve.points().getFirst().equity());
    }

    /** Every BalanceChanged in the outbox, in order, as the consumer would get it. */
    private void replayEvents() {
        for (BalanceChanged event : LedgerTestInfrastructure.events(jdbc)) {
            projectionListener.onBalanceChanged(event);
        }
    }

    private List<Map<String, Object>> readModel() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT user_id, asset, qty::text, cost::text, avg_cost::text, balance_version FROM position"
                        + " ORDER BY user_id, asset");
        rows.addAll(jdbc.queryForList("SELECT user_id, day, realized_pnl::text FROM pnl_daily ORDER BY user_id, day"));
        return rows;
    }

    private Map<String, Object> position(String asset) {
        return jdbc.queryForMap("SELECT * FROM position WHERE user_id = ? AND asset = ?", ALICE, asset);
    }

    private BigDecimal balance(String asset) {
        return jdbc.queryForObject(
                "SELECT available + frozen FROM account_balance WHERE user_id = ? AND asset = ?",
                BigDecimal.class,
                ALICE,
                asset);
    }

    private BigDecimal fees(String asset) {
        return jdbc.queryForObject(
                "SELECT coalesce(sum(amount), 0) FROM ledger_entry WHERE user_id = '0' AND account_type = 'FEE'"
                        + " AND asset = ?",
                BigDecimal.class,
                asset);
    }

    private BigDecimal realizedToday() {
        return jdbc.queryForObject(
                "SELECT coalesce(sum(realized_pnl), 0) FROM pnl_daily WHERE user_id = ? AND day = ?",
                BigDecimal.class,
                ALICE,
                LocalDate.now(ZoneOffset.UTC));
    }
}
