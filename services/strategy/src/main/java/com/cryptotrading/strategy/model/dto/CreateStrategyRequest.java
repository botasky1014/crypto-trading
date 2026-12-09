package com.cryptotrading.strategy.model.dto;

import com.cryptotrading.strategy.model.enums.StrategyType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Map;

/**
 * {@code POST /api/strategies}. The instance is created PAUSED.
 *
 * @param symbol an active pair, e.g. {@code BTC/USD}
 * @param params parameters, valid against the type's JSON Schema (decimal values as strings)
 */
public record CreateStrategyRequest(
        @NotNull StrategyType type,
        @NotBlank String symbol,
        @NotNull Map<String, Object> params) {}
