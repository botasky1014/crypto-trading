package com.cryptotrading.strategy.strategy;

import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.enums.StrategyType;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** MA_CROSS instances (P7-T06). */
@Component
public class MaCrossLogicFactory implements StrategyLogicFactory {

    static final JsonMapper JSON = JsonMapper.builder().build();

    @Override
    public StrategyType type() {
        return StrategyType.MA_CROSS;
    }

    @Override
    public StrategyLogic create(RunningInstance instance, @Nullable String state, StrategyContext context) {
        MaCrossParams params = MaCrossParams.of(JSON.readTree(instance.params()));
        MaCrossState prior = state == null ? null : JSON.readValue(state, MaCrossState.class);
        return new MaCrossLogic(instance.id(), instance.version(), params, prior, context);
    }
}
