package com.cryptotrading.strategy.model.dto;

import com.cryptotrading.strategy.model.enums.StrategyType;
import java.util.Map;

/**
 * {@code GET /api/strategies/types}: a built-in strategy and the JSON Schema of its parameters, from which the
 * frontend builds the form (P7-T10).
 *
 * @param paramsSchema JSON Schema (draft 2020-12); the DCA intervals are those allowed in {@code strategy.yaml}
 */
public record StrategyTypeView(StrategyType type, Map<String, Object> paramsSchema) {}
