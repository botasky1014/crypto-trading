package com.cryptotrading.alpacamock.model.dto;

import java.time.Instant;
import java.time.LocalDate;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** {@code GET /v2/account}: the fields of Alpaca's Account object; amounts are strings. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AccountDto(
        String id,
        String accountNumber,
        String status,
        String cryptoStatus,
        int cryptoTier,
        String currency,
        String cash,
        String buyingPower,
        String regtBuyingPower,
        String effectiveBuyingPower,
        String nonMarginableBuyingPower,
        String portfolioValue,
        String equity,
        String lastEquity,
        String longMarketValue,
        String shortMarketValue,
        String positionMarketValue,
        String initialMargin,
        String maintenanceMargin,
        String lastMaintenanceMargin,
        String sma,
        String multiplier,
        String accruedFees,
        String pendingTransferIn,
        boolean patternDayTrader,
        boolean tradingBlocked,
        boolean transfersBlocked,
        boolean accountBlocked,
        boolean tradeSuspendedByUser,
        boolean shortingEnabled,
        Instant createdAt,
        LocalDate balanceAsof) {}
