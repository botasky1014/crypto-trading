package com.cryptotrading.ledger.projection.model.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * {@code GET /api/portfolio}: the signed-in user's holdings valued at the last trade prices (design.md 5.4.7).
 *
 * @param equity total value in USD
 * @param realizedPnlToday realized profit of the current UTC day, fees included (negative: loss)
 * @param realizedPnlTotal realized profit of all days
 * @param unrealizedPnl sum of the positions' unrealized profit (priced positions only)
 * @param asOf when the values were computed
 */
public record PortfolioResponse(
        BigDecimal equity,
        BigDecimal realizedPnlToday,
        BigDecimal realizedPnlTotal,
        BigDecimal unrealizedPnl,
        Instant asOf,
        List<PositionView> positions) {}
