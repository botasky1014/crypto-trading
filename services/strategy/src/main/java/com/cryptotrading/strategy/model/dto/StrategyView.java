package com.cryptotrading.strategy.model.dto;

import com.cryptotrading.strategy.model.enums.StrategyStatus;
import com.cryptotrading.strategy.model.enums.StrategyType;
import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A strategy instance of the signed-in user.
 *
 * @param status RUNNING or PAUSED (deleted instances are not returned)
 * @param nextRunAt when a time-driven strategy runs next
 * @param signalCount signals the instance produced so far
 */
public record StrategyView(
        long id,
        StrategyType type,
        String symbol,
        Map<String, Object> params,
        StrategyStatus status,
        @Nullable Instant nextRunAt,
        @Nullable Instant startedAt,
        @Nullable Instant pausedAt,
        Instant createdAt,
        Instant updatedAt,
        long signalCount) {}
