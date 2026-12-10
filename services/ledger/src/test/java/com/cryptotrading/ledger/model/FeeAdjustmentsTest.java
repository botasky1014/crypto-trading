package com.cryptotrading.ledger.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.ledger.model.FeeAdjustments.Adjustment;
import com.cryptotrading.ledger.model.FeeAdjustments.DayAsset;
import com.cryptotrading.ledger.model.FeeAdjustments.Plan;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FeeAdjustmentsTest {

    static final LocalDate DAY = LocalDate.parse("2026-12-10");
    static final DayAsset USD = new DayAsset(DAY, "USD");
    static final DayAsset BTC = new DayAsset(DAY, "BTC");

    static BigDecimal d(String value) {
        return new BigDecimal(value);
    }

    @Test
    void overchargedFeeIsRefundedToPlatform() {
        Plan plan = FeeAdjustments.plan(Map.of(USD, d("0.25")), Map.of(USD, d("0.2345")));

        assertThat(plan.waiting()).isEmpty();
        assertThat(plan.adjustments()).singleElement().satisfies(a -> {
            assertThat(a.key()).isEqualTo(USD);
            assertThat(a.refund()).isEqualByComparingTo("0.0155");
        });
    }

    @Test
    void underchargedFeeIsChargedToPlatform() {
        Plan plan = FeeAdjustments.plan(Map.of(BTC, d("0.000001027")), Map.of(BTC, d("0.000001028")));

        assertThat(plan.adjustments())
                .extracting(Adjustment::refund)
                .singleElement()
                .satisfies(refund -> assertThat(refund).isEqualByComparingTo("-0.000000001"));
    }

    @Test
    void equalFeesPostNothing() {
        Plan plan = FeeAdjustments.plan(Map.of(USD, d("0.25")), Map.of(USD, d("0.250000")));

        assertThat(plan.adjustments()).isEmpty();
        assertThat(plan.waiting()).isEmpty();
    }

    @Test
    void ledgerFeeWithoutAlpacaFeeWaits() {
        Plan plan = FeeAdjustments.plan(Map.of(USD, d("0.25"), BTC, d("0.000001")), Map.of(BTC, d("0.000001")));

        assertThat(plan.adjustments()).isEmpty();
        assertThat(plan.waiting()).containsExactly(USD);
    }

    @Test
    void alpacaFeeWithoutLedgerFeeIsCharged() {
        Plan plan = FeeAdjustments.plan(Map.of(), Map.of(USD, d("0.10")));

        assertThat(plan.adjustments())
                .extracting(Adjustment::refund)
                .singleElement()
                .satisfies(refund -> assertThat(refund).isEqualByComparingTo("-0.10"));
    }

    @Test
    void feeSettledAfterMidnightWaitsOnTheNextDay() {
        // Alpaca counts the fill on its day, the ledger on the day it was settled: the day before is charged, the
        // next day waits for an Alpaca fee of the asset (documented in design.md 5.4.5).
        DayAsset next = new DayAsset(DAY.plusDays(1), "USD");
        Plan plan = FeeAdjustments.plan(Map.of(next, d("0.10")), Map.of(USD, d("0.10")));

        assertThat(plan.adjustments()).extracting(Adjustment::key).containsExactly(USD);
        assertThat(plan.waiting()).containsExactly(next);
    }

    @Test
    void adjustmentsAreInDayAndAssetOrder() {
        DayAsset earlierEth = new DayAsset(DAY.minusDays(1), "ETH");
        Plan plan = FeeAdjustments.plan(
                Map.of(USD, d("2"), BTC, d("2"), earlierEth, d("2")),
                Map.of(USD, d("1"), BTC, d("1"), earlierEth, d("1")));

        assertThat(plan.adjustments()).extracting(Adjustment::key).containsExactly(earlierEth, BTC, USD);
    }
}
