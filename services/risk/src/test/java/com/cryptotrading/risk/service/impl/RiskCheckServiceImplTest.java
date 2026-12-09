package com.cryptotrading.risk.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cryptotrading.risk.config.RiskProperties;
import com.cryptotrading.risk.model.dto.AssetRules;
import com.cryptotrading.risk.model.dto.CheckResult;
import com.cryptotrading.risk.model.dto.OrderCheck;
import com.cryptotrading.risk.model.dto.PortfolioSnapshot;
import com.cryptotrading.risk.model.enums.AssetStatus;
import com.cryptotrading.risk.model.enums.OrderSide;
import com.cryptotrading.risk.model.enums.OrderSource;
import com.cryptotrading.risk.model.enums.OrderType;
import com.cryptotrading.risk.model.enums.RiskRule;
import com.cryptotrading.risk.service.AssetRulesService;
import com.cryptotrading.risk.service.DeadlineExceededException;
import com.cryptotrading.risk.service.MarketPriceService;
import com.cryptotrading.risk.service.OrderRateService;
import com.cryptotrading.risk.service.PortfolioService;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** Every rule of design.md 5.5 with a passing and a rejected order. */
class RiskCheckServiceImplTest {

    static final String USER = "user-1";
    static final AssetRules BTC = new AssetRules(
            "BTC/USD",
            AssetStatus.ACTIVE,
            new BigDecimal("0.000022"),
            new BigDecimal("0.000000001"),
            new BigDecimal("0.000000001"),
            new BigDecimal("10"));

    final Map<String, AssetRules> assets = new HashMap<>(Map.of("BTC/USD", BTC));

    @Nullable
    BigDecimal referencePrice = new BigDecimal("50000");

    long ordersInWindow = 1;
    final AtomicInteger rateCalls = new AtomicInteger();

    @Nullable
    PortfolioSnapshot snapshot;

    final RiskProperties properties = new RiskProperties();
    RiskCheckServiceImpl service;

    @BeforeEach
    void setUp() {
        AssetRulesService assetRules = new AssetRulesService() {
            @Override
            public Optional<AssetRules> find(String symbol) {
                return Optional.ofNullable(assets.get(symbol));
            }

            @Override
            public void evict(Collection<String> symbols) {}
        };
        MarketPriceService prices = (symbol, side) -> Optional.ofNullable(referencePrice);
        OrderRateService orderRate = userId -> {
            rateCalls.incrementAndGet();
            return ordersInWindow;
        };
        PortfolioService portfolio = userId -> Optional.ofNullable(snapshot);
        service = new RiskCheckServiceImpl(assetRules, prices, orderRate, portfolio, properties);
    }

    CheckResult check(OrderCheck order) {
        return service.check(order, () -> false);
    }

    static OrderCheck limit(OrderSide side, String qty, String price) {
        return new OrderCheck(
                USER,
                "BTC/USD",
                side,
                OrderType.LIMIT,
                new BigDecimal(qty),
                null,
                new BigDecimal(price),
                OrderSource.MANUAL);
    }

    static OrderCheck marketQty(OrderSide side, String qty, OrderSource source) {
        return new OrderCheck(USER, "BTC/USD", side, OrderType.MARKET, new BigDecimal(qty), null, null, source);
    }

    static OrderCheck marketNotional(OrderSide side, String notional) {
        return new OrderCheck(
                USER, "BTC/USD", side, OrderType.MARKET, null, new BigDecimal(notional), null, OrderSource.MANUAL);
    }

    static void assertRejected(CheckResult result, RiskRule rule) {
        assertThat(result.passed()).isFalse();
        assertThat(result.rule()).isEqualTo(rule);
        assertThat(result.message()).isNotBlank();
    }

    @Test
    void anOrderWithinEveryRulePasses() {
        CheckResult result = check(limit(OrderSide.BUY, "0.001", "50000"));

        assertThat(result.passed()).isTrue();
        assertThat(result.rule()).isNull();
        assertThat(rateCalls).hasValue(1);
    }

    @Nested
    class R01 {

        @Test
        void aKnownActivePairPasses() {
            assertThat(check(limit(OrderSide.SELL, "0.001", "50000")).passed()).isTrue();
        }

        @Test
        void anUnknownPairIsRejected() {
            OrderCheck order = new OrderCheck(
                    USER,
                    "XYZ/USD",
                    OrderSide.BUY,
                    OrderType.LIMIT,
                    BigDecimal.ONE,
                    null,
                    BigDecimal.TEN,
                    OrderSource.MANUAL);

            assertRejected(check(order), RiskRule.R01);
        }

        @Test
        void anInactivePairIsRejected() {
            assets.put(
                    "BTC/USD",
                    new AssetRules(
                            "BTC/USD",
                            AssetStatus.INACTIVE,
                            BTC.minOrderSize(),
                            BTC.qtyIncrement(),
                            BTC.priceIncrement(),
                            BTC.minOrderNotional()));

            assertRejected(check(limit(OrderSide.BUY, "0.001", "50000")), RiskRule.R01);
        }
    }

    @Nested
    class R02 {

        @Test
        void quantityAndPriceOnTheStepsPass() {
            assertThat(check(limit(OrderSide.BUY, "0.000300001", "50000.000000001"))
                            .passed())
                    .isTrue();
        }

        @Test
        void aQuantityOffTheStepIsRejected() {
            assertRejected(check(limit(OrderSide.BUY, "0.0010000001", "50000")), RiskRule.R02);
        }

        @Test
        void aQuantityBelowTheMinimumIsRejected() {
            // The plan's example: 0.00001 BTC is below min_order_size.
            assertRejected(check(limit(OrderSide.BUY, "0.00001", "1")), RiskRule.R02);
        }

        @Test
        void aPriceOffTheStepIsRejected() {
            assertRejected(check(limit(OrderSide.BUY, "0.001", "50000.0000000001")), RiskRule.R02);
        }

        @Test
        void aNonPositiveQuantityIsRejected() {
            assertRejected(check(limit(OrderSide.BUY, "0", "50000")), RiskRule.R02);
        }

        @Test
        void aBuyBelowTenDollarsIsRejectedButASellIsNot() {
            // 0.00019 * 50000 = 9.5 USD
            assertRejected(check(limit(OrderSide.BUY, "0.00019", "50000")), RiskRule.R02);
            assertThat(check(limit(OrderSide.SELL, "0.00019", "50000")).passed())
                    .isTrue();
        }

        @Test
        void theBuyMinimumFallsBackToTheSettingWhenThePairHasNone() {
            assets.put(
                    "BTC/USD",
                    new AssetRules(
                            "BTC/USD",
                            AssetStatus.ACTIVE,
                            BTC.minOrderSize(),
                            BTC.qtyIncrement(),
                            BTC.priceIncrement(),
                            null));
            properties.setMinBuyNotional(new BigDecimal("20"));

            assertRejected(check(marketNotional(OrderSide.BUY, "15")), RiskRule.R02);
            assertThat(check(marketNotional(OrderSide.BUY, "20")).passed()).isTrue();
        }

        @Test
        void aNotionalOrderIsCheckedAgainstTheMinimumQuantity() {
            // 1 USD / 50000 = 0.00002 BTC < 0.000022
            assertRejected(check(marketNotional(OrderSide.SELL, "1")), RiskRule.R02);
            assertThat(check(marketNotional(OrderSide.SELL, "2")).passed()).isTrue();
        }
    }

    @Nested
    class R03 {

        @Test
        void exactlyTheLimitPasses() {
            // 4 * 50000 = 200000 USD
            assertThat(check(limit(OrderSide.BUY, "4", "50000")).passed()).isTrue();
        }

        @Test
        void aboveTheLimitIsRejected() {
            assertRejected(check(limit(OrderSide.BUY, "4.000000001", "50000")), RiskRule.R03);
            assertRejected(check(marketNotional(OrderSide.BUY, "200000.01")), RiskRule.R03);
        }
    }

    @Nested
    class R04 {

        @Test
        void aLimitPriceWithinTenPercentPasses() {
            assertThat(check(limit(OrderSide.BUY, "0.001", "55000")).passed()).isTrue();
            assertThat(check(limit(OrderSide.SELL, "0.001", "45000")).passed()).isTrue();
        }

        @Test
        void aLimitPriceFurtherThanTenPercentIsRejected() {
            assertRejected(check(limit(OrderSide.BUY, "0.001", "55000.000000001")), RiskRule.R04);
            assertRejected(check(limit(OrderSide.SELL, "0.001", "44999.999999999")), RiskRule.R04);
        }

        @Test
        void aLimitOrderWithoutReferencePricePasses() {
            referencePrice = null;

            assertThat(check(limit(OrderSide.BUY, "0.001", "90000")).passed()).isTrue();
        }

        @Test
        void aMarketOrderNeedsAReferencePrice() {
            assertThat(check(marketQty(OrderSide.BUY, "0.001", OrderSource.MANUAL))
                            .passed())
                    .isTrue();

            referencePrice = null;
            CheckResult result = check(marketQty(OrderSide.BUY, "0.001", OrderSource.MANUAL));

            assertRejected(result, RiskRule.R04);
            assertThat(result.message()).startsWith("NO_REFERENCE_PRICE");
        }

        @Test
        void aChangedThresholdAppliesToTheNextCheck() {
            OrderCheck order = limit(OrderSide.BUY, "0.001", "57500");
            assertRejected(check(order), RiskRule.R04);

            properties.setMaxPriceDeviation(new BigDecimal("0.20"));

            assertThat(check(order).passed()).isTrue();
        }
    }

    @Nested
    class R05 {

        @Test
        void theLimitItselfPasses() {
            ordersInWindow = 30;

            assertThat(check(limit(OrderSide.BUY, "0.001", "50000")).passed()).isTrue();
        }

        @Test
        void oneMoreIsRejected() {
            ordersInWindow = 31;

            assertRejected(check(limit(OrderSide.BUY, "0.001", "50000")), RiskRule.R05);
        }

        @Test
        void ordersRejectedByAnEarlierRuleAreNotCounted() {
            check(limit(OrderSide.BUY, "0.00001", "50000"));

            assertThat(rateCalls).hasValue(0);
        }
    }

    @Nested
    class R06 {

        @BeforeEach
        void lostHalfToday() {
            snapshot = new PortfolioSnapshot(
                    new BigDecimal("1000"), new BigDecimal("500"), new BigDecimal("500"), Map.of());
        }

        @Test
        void isOffByDefault() {
            assertThat(properties.getDailyLossLimit().isEnabled()).isFalse();
            assertThat(check(limit(OrderSide.BUY, "0.001", "50000")).passed()).isTrue();
        }

        @Test
        void whenOnALossBelowTheLimitPasses() {
            properties.getDailyLossLimit().setEnabled(true);
            snapshot = new PortfolioSnapshot(
                    new BigDecimal("1000"), new BigDecimal("499.99"), new BigDecimal("500"), Map.of());

            assertThat(check(limit(OrderSide.BUY, "0.001", "50000")).passed()).isTrue();
        }

        @Test
        void whenOnTheLimitRejects() {
            properties.getDailyLossLimit().setEnabled(true);

            assertRejected(check(limit(OrderSide.BUY, "0.001", "50000")), RiskRule.R06);
        }

        @Test
        void sellsAreNotLimited() {
            // User decision 2026-12-09: after the loss limit the user can still sell to exit positions.
            properties.getDailyLossLimit().setEnabled(true);

            assertThat(check(limit(OrderSide.SELL, "0.001", "50000")).passed()).isTrue();
        }

        @Test
        void whenOnWithoutPortfolioFiguresPasses() {
            properties.getDailyLossLimit().setEnabled(true);
            snapshot = null;

            assertThat(check(limit(OrderSide.BUY, "0.001", "50000")).passed()).isTrue();
        }
    }

    @Nested
    class R07 {

        @BeforeEach
        void holdsSomeBitcoin() {
            // 1000 USD in total, 700 of it BTC.
            snapshot = new PortfolioSnapshot(
                    new BigDecimal("1000"),
                    BigDecimal.ZERO,
                    new BigDecimal("1000"),
                    Map.of("BTC", new BigDecimal("700")));
        }

        @Test
        void isOffByDefault() {
            assertThat(properties.getConcentrationLimit().isEnabled()).isFalse();
            assertThat(check(limit(OrderSide.BUY, "0.004", "50000")).passed()).isTrue();
        }

        @Test
        void whenOnABuyUpToTheShareLimitPasses() {
            properties.getConcentrationLimit().setEnabled(true);

            // 700 + 100 = 80%
            assertThat(check(limit(OrderSide.BUY, "0.002", "50000")).passed()).isTrue();
        }

        @Test
        void whenOnABuyAboveTheShareLimitIsRejected() {
            properties.getConcentrationLimit().setEnabled(true);

            // 700 + 150 = 85%
            assertRejected(check(limit(OrderSide.BUY, "0.003", "50000")), RiskRule.R07);
        }

        @Test
        void sellsAreNotLimited() {
            properties.getConcentrationLimit().setEnabled(true);

            assertThat(check(limit(OrderSide.SELL, "0.003", "50000")).passed()).isTrue();
        }
    }

    @Nested
    class ResetOrders {

        @Test
        void onlyR01ToR03Apply() {
            referencePrice = null;
            ordersInWindow = 1_000;
            properties.getDailyLossLimit().setEnabled(true);
            snapshot = new PortfolioSnapshot(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, Map.of());

            CheckResult result = check(marketQty(OrderSide.SELL, "0.001", OrderSource.RESET));

            assertThat(result.passed()).isTrue();
            assertThat(rateCalls).hasValue(0);
        }

        @Test
        void areStillCheckedByR01ToR03() {
            assertRejected(check(marketQty(OrderSide.SELL, "0.0000001", OrderSource.RESET)), RiskRule.R02);
        }
    }

    @Test
    void anExpiredDeadlineStopsTheCheck() {
        assertThatThrownBy(() -> service.check(limit(OrderSide.BUY, "0.001", "50000"), () -> true))
                .isInstanceOf(DeadlineExceededException.class)
                .hasMessageContaining("R01");
        assertThat(rateCalls).hasValue(0);
    }

    @Test
    void aDeadlinePassingDuringTheCheckStopsBeforeTheNextRule() {
        AtomicInteger calls = new AtomicInteger();

        // Expires at the fourth rule (R04): the order counter (R05) is never touched.
        assertThatThrownBy(
                        () -> service.check(limit(OrderSide.BUY, "0.001", "50000"), () -> calls.incrementAndGet() > 3))
                .isInstanceOf(DeadlineExceededException.class)
                .hasMessageContaining("R04");
        assertThat(rateCalls).hasValue(0);
    }
}
