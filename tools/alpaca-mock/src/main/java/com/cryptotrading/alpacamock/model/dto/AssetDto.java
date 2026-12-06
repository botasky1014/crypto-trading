package com.cryptotrading.alpacamock.model.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** {@code GET /v2/assets}: a crypto pair. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AssetDto(
        String id,
        @JsonProperty("class") String assetClass,
        String exchange,
        String symbol,
        String name,
        String status,
        boolean tradable,
        boolean marginable,
        boolean shortable,
        boolean easyToBorrow,
        boolean fractionable,
        String minOrderSize,
        String minTradeIncrement,
        String priceIncrement) {}
