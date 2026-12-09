package com.cryptotrading.api.ledger;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/**
 * {@code GET /internal/portfolio/{userId}/summary} (P7-T02): what risk R06 / R07 need from the portfolio read model,
 * the same figures as the Redis cache {@code pf:summary:{userId}} (design.md 5.4.7). All amounts in USD; a user
 * without holdings gets zeros.
 *
 * @param initialFunds USD allocated since the last reset (opening, top-ups)
 * @param equity value of all the user's assets at the last prices
 * @param realizedPnlToday realized profit of {@code day} (negative: loss), fees included
 * @param day the UTC day of {@code realizedPnlToday}
 * @param asOf when the figures were computed
 * @param assetValues value per held asset, USD included (e.g. {@code BTC → 123.45})
 */
public record PortfolioSummaryResponse(
        String userId,
        BigDecimal initialFunds,
        BigDecimal equity,
        BigDecimal realizedPnlToday,
        LocalDate day,
        Instant asOf,
        Map<String, BigDecimal> assetValues) {

    public PortfolioSummaryResponse {
        assetValues = Map.copyOf(assetValues);
    }
}
