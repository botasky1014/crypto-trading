package com.cryptotrading.alpaca.model.trading;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * An open position ({@code GET /v2/positions}). Crypto symbols come without the slash here
 * (e.g. {@code BTCUSD}).
 */
public record Position(
        String assetId,
        String symbol,
        @Nullable String exchange,
        @Nullable String assetClass,
        BigDecimal qty,
        @Nullable BigDecimal qtyAvailable,
        @Nullable String side,
        @Nullable BigDecimal avgEntryPrice,
        @Nullable BigDecimal marketValue,
        @Nullable BigDecimal costBasis,
        @Nullable BigDecimal currentPrice,
        @Nullable BigDecimal unrealizedPl) {}
