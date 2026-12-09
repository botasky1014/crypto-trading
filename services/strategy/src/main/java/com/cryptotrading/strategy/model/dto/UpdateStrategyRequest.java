package com.cryptotrading.strategy.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Map;

/** {@code PUT /api/strategies/{id}}: new pair and parameters of a PAUSED instance (its type stays). */
public record UpdateStrategyRequest(
        @NotBlank String symbol, @NotNull Map<String, Object> params) {}
