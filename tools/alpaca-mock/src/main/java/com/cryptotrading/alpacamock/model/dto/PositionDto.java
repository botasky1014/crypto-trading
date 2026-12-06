package com.cryptotrading.alpacamock.model.dto;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** {@code GET /v2/positions}. Alpaca writes the symbol of a crypto position without the slash ({@code BTCUSD}). */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record PositionDto(
        String assetId,
        String symbol,
        String exchange,
        String assetClass,
        boolean assetMarginable,
        String qty,
        String qtyAvailable,
        String avgEntryPrice,
        String side,
        String marketValue,
        String costBasis,
        String unrealizedPl,
        String unrealizedPlpc,
        String currentPrice) {}
