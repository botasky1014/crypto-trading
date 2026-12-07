package com.cryptotrading.risk.model.dto;

import java.math.BigDecimal;
import java.util.Map;

/**
 * What R06 and R07 need from the portfolio read model (ledger, P7). All amounts in USD.
 *
 * @param initialFunds the user's funds at the start (opening amount, after resets the new start)
 * @param realizedLossToday realized loss of the current UTC day, positive for a loss
 * @param totalValue value of all the user's assets
 * @param assetValues value per asset (e.g. {@code BTC}); a missing asset is worth 0
 */
public record PortfolioSnapshot(
        BigDecimal initialFunds,
        BigDecimal realizedLossToday,
        BigDecimal totalValue,
        Map<String, BigDecimal> assetValues) {

    public PortfolioSnapshot {
        assetValues = Map.copyOf(assetValues);
    }

    public BigDecimal valueOf(String asset) {
        return assetValues.getOrDefault(asset, BigDecimal.ZERO);
    }
}
