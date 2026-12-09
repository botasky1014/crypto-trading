package com.cryptotrading.strategy.strategy;

import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.enums.StrategyType;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** DCA instances (P7-T07). */
@Component
public class DcaLogicFactory implements StrategyLogicFactory {

    @Override
    public StrategyType type() {
        return StrategyType.DCA;
    }

    @Override
    public StrategyLogic create(RunningInstance instance, @Nullable String state, StrategyContext context) {
        DcaParams params = DcaParams.of(MaCrossLogicFactory.JSON.readTree(instance.params()));
        DcaState prior = state == null ? null : MaCrossLogicFactory.JSON.readValue(state, DcaState.class);
        return new DcaLogic(instance.id(), instance.symbol(), instance.startedAt(), params, prior, context);
    }
}
