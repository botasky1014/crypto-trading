package com.cryptotrading.strategy.model.dto;

import com.cryptotrading.strategy.model.enums.StrategyStatus;
import com.cryptotrading.strategy.model.enums.StrategyType;
import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Before / after snapshot of {@code STRATEGY} audit records. */
public record StrategySnapshot(
        long id,
        String userId,
        StrategyType type,
        String symbol,
        Map<String, Object> params,
        StrategyStatus status,
        @Nullable Instant nextRunAt) {}
