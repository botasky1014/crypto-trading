package com.cryptotrading.strategy.model.dto;

import com.cryptotrading.strategy.model.enums.StrategyType;

/**
 * A RUNNING strategy instance as the scheduler sees it.
 *
 * @param params JSON object of the instance's parameters
 * @param version row version: it changes with every pause, start or update, so a runner of an older version is
 *     replaced (an instance paused, changed and started again between two rebalances)
 */
public record RunningInstance(long id, String userId, StrategyType type, String symbol, String params, long version) {}
