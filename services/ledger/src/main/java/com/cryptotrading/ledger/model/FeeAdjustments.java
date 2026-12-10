package com.cryptotrading.ledger.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The daily fee adjustment (design.md 5.4.5 step 2, P8-T09) as pure arithmetic. Alpaca's {@code CFEE} activities
 * carry no order ID, so the fees are compared per UTC day and asset, and the whole difference goes to PLATFORM
 * (decided 2026-12-10).
 *
 * <p>The ledger side is net of the adjustments already posted for the day, so running again posts only what is left
 * (nothing when nothing changed). An asset-day with a ledger fee but no Alpaca fee is waiting: Alpaca has not posted
 * the day yet (or lost it, as alpaca-mock does on a restart); refunding the whole estimate would be wrong.
 */
public final class FeeAdjustments {

    private FeeAdjustments() {}

    /** One UTC day of one asset. */
    public record DayAsset(LocalDate day, String asset) implements Comparable<DayAsset> {

        @Override
        public int compareTo(DayAsset other) {
            int byDay = day.compareTo(other.day);
            return byDay != 0 ? byDay : asset.compareTo(other.asset);
        }
    }

    /**
     * A difference to post.
     *
     * @param ledgerFee the ledger's fee for the day, net of earlier adjustments
     * @param alpacaFee Alpaca's fee for the day
     * @param refund {@code ledgerFee - alpacaFee}: &gt; 0 gives PLATFORM money back, &lt; 0 charges more
     */
    public record Adjustment(DayAsset key, BigDecimal ledgerFee, BigDecimal alpacaFee, BigDecimal refund) {}

    /** The differences to post and the asset-days still waiting for Alpaca's activities, in day and asset order. */
    public record Plan(List<Adjustment> adjustments, List<DayAsset> waiting) {}

    /**
     * The differences of the given asset-days.
     *
     * @param ledgerFees per asset-day, the PLATFORM FEE account's FEE entries plus the FEE_ADJUST entries of that day
     * @param alpacaFees per asset-day, the sum of Alpaca's {@code CFEE} amounts (positive)
     */
    public static Plan plan(Map<DayAsset, BigDecimal> ledgerFees, Map<DayAsset, BigDecimal> alpacaFees) {
        TreeSet<DayAsset> keys = new TreeSet<>(ledgerFees.keySet());
        keys.addAll(alpacaFees.keySet());
        List<Adjustment> adjustments = new ArrayList<>();
        List<DayAsset> waiting = new ArrayList<>();
        for (DayAsset key : keys) {
            BigDecimal ledger = ledgerFees.getOrDefault(key, BigDecimal.ZERO);
            BigDecimal alpaca = alpacaFees.getOrDefault(key, BigDecimal.ZERO);
            if (alpaca.signum() == 0 && ledger.signum() != 0) {
                waiting.add(key);
                continue;
            }
            BigDecimal refund = ledger.subtract(alpaca);
            if (refund.signum() != 0) {
                adjustments.add(new Adjustment(key, ledger, alpaca, refund));
            }
        }
        return new Plan(List.copyOf(adjustments), List.copyOf(waiting));
    }
}
