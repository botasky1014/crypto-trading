package com.cryptotrading.alpacamock.model.dto;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * {@code POST /v2/orders}. Enum-like fields are strings so that an invalid value gets Alpaca's 422 instead
 * of a parse error; decimals may be JSON strings or numbers.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record PlaceOrderBody(
        @Nullable String symbol,
        @Nullable String side,
        @Nullable String type,
        @Nullable String timeInForce,
        @Nullable BigDecimal qty,
        @Nullable BigDecimal notional,
        @Nullable BigDecimal limitPrice,
        @Nullable BigDecimal stopPrice,
        @Nullable String clientOrderId) {}
