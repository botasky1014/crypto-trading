package com.cryptotrading.ledger.projection.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Average cost and realized profit (design.md 5.4.7): several buys and sells, fees, dust. */
class CostRulesTest {

    private static final Instant AT = Instant.parse("2026-12-09T10:00:00Z");

    private Holding btc = Holding.EMPTY;
    private Holding usd = Holding.EMPTY;
    private BigDecimal btcBalance = BigDecimal.ZERO;
    private BigDecimal usdBalance = new BigDecimal("10000");
    private BigDecimal realized = BigDecimal.ZERO;

    @Test
    void buysAverageTheCost() {
        buy("0.1", "50000"); // 5000 USD
        buy("0.1", "60000"); // 6000 USD
        assertThat(btc.qty()).isEqualByComparingTo("0.2");
        assertThat(btc.cost()).isEqualByComparingTo("11000");
        assertThat(btc.avgCost()).isEqualByComparingTo("55000");
        assertThat(realized).isZero();
    }

    @Test
    void sellsRealizeAgainstTheAverageCost() {
        buy("0.1", "50000");
        buy("0.1", "60000");
        // Average 55000: selling 0.05 at 70000 realizes 0.05 × (70000 − 55000) = 750.
        sell("0.05", "70000");
        assertThat(realized).isEqualByComparingTo("750");
        assertThat(btc.qty()).isEqualByComparingTo("0.15");
        assertThat(btc.avgCost()).isEqualByComparingTo("55000");
        // Buying again moves the average: (0.15 × 55000 + 0.05 × 40000) / 0.2 = 51250.
        buy("0.05", "40000");
        assertThat(btc.avgCost()).isEqualByComparingTo("51250");
        // Selling at a loss: 0.1 × (45000 − 51250) = −625.
        sell("0.1", "45000");
        assertThat(realized).isEqualByComparingTo("125");
        // Selling the rest realizes its whole remaining cost: 0.1 × (52000 − 51250) = 75.
        sell("0.1", "52000");
        assertThat(realized).isEqualByComparingTo("200");
        assertThat(btc).isEqualTo(Holding.EMPTY);
        assertThat(usd.qty()).isEqualByComparingTo(usdBalance);
    }

    @Test
    void aFeeInTheAssetRaisesTheAverageCost() {
        buy("0.1", "50000");
        // 0.25 % of the received BTC.
        apply(event("BTC", "-0.00025", "FEE"));
        assertThat(btc.qty()).isEqualByComparingTo("0.09975");
        assertThat(btc.cost()).isEqualByComparingTo("5000");
        assertThat(btc.avgCost())
                .isEqualByComparingTo(
                        new BigDecimal("5000").divide(new BigDecimal("0.09975"), 18, java.math.RoundingMode.DOWN));
        // Selling everything at the buy price loses exactly the fee: 0.09975 × 50000 − 5000 = −12.5.
        sell("0.09975", "50000");
        assertThat(realized).isEqualByComparingTo("-12.5");
    }

    @Test
    void aFeeInUsdIsARealizedLoss() {
        buy("0.1", "50000");
        sell("0.1", "50000");
        apply(event("USD", "-12.5", "FEE"));
        assertThat(realized).isEqualByComparingTo("-12.5");
        apply(event("USD", "2.5", "FEE_ADJUST"));
        assertThat(realized).isEqualByComparingTo("-10");
        assertThat(usd.cost()).isEqualByComparingTo(usdBalance);
    }

    @Test
    void aFeeRefundInTheAssetLowersTheAverageCost() {
        buy("0.1", "50000");
        apply(event("BTC", "-0.001", "FEE"));
        apply(event("BTC", "0.0005", "FEE_ADJUST"));
        assertThat(btc.qty()).isEqualByComparingTo("0.0995");
        assertThat(btc.cost()).isEqualByComparingTo("5000");
        assertThat(realized).isZero();
    }

    @Test
    void dustLeavesAtItsCostAsALoss() {
        buy("0.1", "50000");
        sell("0.09999", "50000");
        // 0.00001 BTC left, cost 0.5 USD: the reset takes it without proceeds.
        apply(event("BTC", "-0.00001", "DUST"));
        assertThat(btc).isEqualTo(Holding.EMPTY);
        assertThat(realized).isEqualByComparingTo("-0.5");
    }

    @Test
    void freezesAndFundingDoNotRealizeAnything() {
        buy("0.1", "50000");
        apply(event("BTC", "0", "FREEZE"));
        apply(event("USD", "-5000", "RECLAIM"));
        apply(event("USD", "10000", "ALLOCATE"));
        assertThat(btc.cost()).isEqualByComparingTo("5000");
        assertThat(realized).isZero();
        assertThat(usd.qty()).isEqualByComparingTo(usdBalance);
    }

    @Test
    void anAssetLeavingWithoutATradeLeavesAtCost() {
        buy("0.2", "50000");
        apply(event("BTC", "-0.1", "RECONCILE"));
        assertThat(btc.qty()).isEqualByComparingTo("0.1");
        assertThat(btc.avgCost()).isEqualByComparingTo("50000");
        assertThat(realized).isZero();
    }

    @Test
    void theLegsMayComeInEitherOrder() {
        ProjectionEvent usdLeg = leg("USD", new BigDecimal("-5000"), new BigDecimal("5000"), "TRADE");
        ProjectionEvent btcLeg = leg("BTC", new BigDecimal("0.1"), new BigDecimal("0.1"), "TRADE");
        CostRules.TradeChanges changes = CostRules.trade(Holding.EMPTY, usdLeg, Holding.EMPTY, btcLeg);
        assertThat(changes.first().holding().qty()).isEqualByComparingTo("5000");
        assertThat(changes.second().holding().cost()).isEqualByComparingTo("5000");
        assertThat(changes.second().holding().avgCost()).isEqualByComparingTo("50000");
    }

    @Test
    void theLastUnitTakesTheRemainingCost() {
        // Thirds do not divide evenly: what is left after selling must not keep a stray cost.
        buy("3", "1");
        sell("1", "1");
        sell("1", "1");
        sell("1", "1");
        assertThat(btc).isEqualTo(Holding.EMPTY);
        assertThat(realized).isEqualByComparingTo("0");
    }

    @Test
    void theLedgersQuantityWinsOverAComputedOne() {
        Holding missed = new Holding(new BigDecimal("0.1"), new BigDecimal("5000"));
        Holding aligned = CostRules.align(missed, new BigDecimal("0.3"), false);
        assertThat(aligned.qty()).isEqualByComparingTo("0.3");
        assertThat(aligned.cost()).isEqualByComparingTo("5000");
        assertThat(CostRules.align(missed, BigDecimal.ZERO, false)).isEqualTo(Holding.EMPTY);
    }

    @Test
    void initialFundsAreTheUsdAllocatedSinceTheLastReset() {
        BigDecimal funds = BigDecimal.ZERO;
        funds = CostRules.initialFunds(funds, event("USD", "1000", "ALLOCATE"));
        // An admin top-up adds.
        funds = CostRules.initialFunds(funds, event("USD", "500", "ALLOCATE"));
        assertThat(funds).isEqualByComparingTo("1500");
        // Trading, fees and freezes keep them.
        funds = CostRules.initialFunds(funds, event("USD", "-12.5", "FEE"));
        funds = CostRules.initialFunds(funds, event("USD", "-100", "FREEZE"));
        funds = CostRules.initialFunds(funds, event("BTC", "1", "ALLOCATE"));
        assertThat(funds).isEqualByComparingTo("1500");
        // A reset takes all USD back and opens again.
        funds = CostRules.initialFunds(funds, event("USD", "-1387.5", "RECLAIM"));
        assertThat(funds).isZero();
        funds = CostRules.initialFunds(funds, event("USD", "1000", "ALLOCATE"));
        assertThat(funds).isEqualByComparingTo("1000");
    }

    private void buy(String qty, String price) {
        BigDecimal amount = new BigDecimal(qty);
        BigDecimal value = amount.multiply(new BigDecimal(price));
        trade(amount, value.negate());
    }

    private void sell(String qty, String price) {
        BigDecimal amount = new BigDecimal(qty);
        trade(amount.negate(), amount.multiply(new BigDecimal(price)));
    }

    /** Both legs of a fill, the asset leg first (as the outbox writes them: BTC sorts before USD). */
    private void trade(BigDecimal qty, BigDecimal usdDelta) {
        btcBalance = btcBalance.add(qty);
        usdBalance = usdBalance.add(usdDelta);
        ProjectionEvent assetLeg = leg("BTC", qty, btcBalance, "TRADE");
        ProjectionEvent usdLeg = leg("USD", usdDelta, usdBalance, "TRADE");
        CostRules.TradeChanges changes = CostRules.trade(btc, assetLeg, usd, usdLeg);
        btc = CostRules.align(changes.first().holding(), btcBalance, false);
        usd = CostRules.align(changes.second().holding(), usdBalance, true);
        realized = realized.add(changes.realized());
    }

    private void apply(ProjectionEvent event) {
        boolean isUsd = event.isUsd();
        Holding.Change change = CostRules.single(isUsd ? usd : btc, event);
        if (isUsd) {
            usd = CostRules.align(change.holding(), event.qtyAfter(), true);
        } else {
            btc = CostRules.align(change.holding(), event.qtyAfter(), false);
        }
        realized = realized.add(change.realized());
    }

    /** A change of one balance; also moves the test's balance. */
    private ProjectionEvent event(String asset, String delta, String entryType) {
        BigDecimal amount = new BigDecimal(delta);
        BigDecimal after;
        if ("USD".equals(asset)) {
            usdBalance = usdBalance.add(amount);
            after = usdBalance;
        } else {
            btcBalance = btcBalance.add(amount);
            after = btcBalance;
        }
        return leg(asset, amount, after, entryType);
    }

    private static ProjectionEvent leg(String asset, BigDecimal delta, BigDecimal after, String entryType) {
        return new ProjectionEvent("u1", asset, delta, after, 1, UUID.randomUUID(), entryType, null, null, AT);
    }
}
