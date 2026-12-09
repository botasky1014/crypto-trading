package com.cryptotrading.strategy.strategy;

import com.cryptotrading.strategy.config.StrategyProperties;
import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.enums.StrategyType;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** Grid instances (P7-T08); settings {@code strategy.grid.*}, read when an instance's logic is created. */
@Component
public class GridLogicFactory implements StrategyLogicFactory {

    private final StrategyProperties properties;

    public GridLogicFactory(StrategyProperties properties) {
        this.properties = properties;
    }

    @Override
    public StrategyType type() {
        return StrategyType.GRID;
    }

    @Override
    public StrategyLogic create(RunningInstance instance, @Nullable String state, StrategyContext context) {
        GridParams params = GridParams.of(MaCrossLogicFactory.JSON.readTree(instance.params()));
        GridState prior = state == null ? null : MaCrossLogicFactory.JSON.readValue(state, GridState.class);
        StrategyProperties.Grid grid = properties.getGrid();
        return new GridLogic(
                instance.id(),
                instance.symbol(),
                instance.startedAt(),
                params,
                new GridLogic.Settings(grid.getRetryAfter(), grid.getBatchSize(), grid.getBatchInterval()),
                prior,
                context);
    }
}
