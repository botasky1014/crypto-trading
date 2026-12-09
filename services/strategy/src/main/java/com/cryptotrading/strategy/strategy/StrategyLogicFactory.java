package com.cryptotrading.strategy.strategy;

import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.enums.StrategyType;
import org.jspecify.annotations.Nullable;

/** Creates the logic of one strategy type (a Spring bean per type, P7-T06 to P7-T08). */
public interface StrategyLogicFactory {

    StrategyType type();

    /**
     * Creates the logic of a running instance, from its snapshot when it ran before.
     *
     * @param state the instance's last snapshot ({@link StrategyLogic#state()}), null for an instance that never ran
     * @param context the time and the signal sink, valid for the logic's whole life
     */
    StrategyLogic create(RunningInstance instance, @Nullable String state, StrategyContext context);
}
