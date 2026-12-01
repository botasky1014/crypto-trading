package com.cryptotrading.alpaca.model.trading;

import java.math.BigDecimal;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** The platform's Alpaca account ({@code GET /v2/account}); only the fields the project uses. */
public record Account(
        String id,
        @Nullable String accountNumber,
        String status,
        @Nullable String cryptoStatus,
        @Nullable String currency,
        @Nullable BigDecimal cash,
        @Nullable BigDecimal equity,
        @Nullable BigDecimal lastEquity,
        @Nullable BigDecimal portfolioValue,
        @Nullable BigDecimal buyingPower,
        // Crypto is bought with cash only: orders are checked against this value.
        @Nullable BigDecimal nonMarginableBuyingPower,
        boolean tradingBlocked,
        boolean accountBlocked,
        @Nullable Instant createdAt) {}
