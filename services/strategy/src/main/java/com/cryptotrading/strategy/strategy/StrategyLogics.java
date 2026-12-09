package com.cryptotrading.strategy.strategy;

import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.enums.BarTimeframe;
import com.cryptotrading.strategy.model.enums.StrategyType;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The logic factories by strategy type. A type without one yet (until P7-T06 to P7-T08 add them) runs an idle logic
 * that reads nothing and keeps no state.
 */
@Component
public class StrategyLogics {

    private static final Logger log = LoggerFactory.getLogger(StrategyLogics.class);

    private final Map<StrategyType, StrategyLogicFactory> factories = new EnumMap<>(StrategyType.class);

    public StrategyLogics(List<StrategyLogicFactory> factories) {
        for (StrategyLogicFactory factory : factories) {
            StrategyLogicFactory previous = this.factories.put(factory.type(), factory);
            if (previous != null) {
                throw new IllegalStateException("Two logic factories for " + factory.type() + ": "
                        + previous.getClass().getName() + " and "
                        + factory.getClass().getName());
            }
        }
    }

    public StrategyLogic create(RunningInstance instance, @Nullable String state, StrategyContext context) {
        StrategyLogicFactory factory = factories.get(instance.type());
        if (factory == null) {
            log.info("No logic for {} yet: instance {} runs idle", instance.type(), instance.id());
            return new IdleLogic();
        }
        return factory.create(instance, state, context);
    }

    /** Reads nothing, does nothing. */
    static final class IdleLogic implements StrategyLogic {

        @Override
        public @Nullable BarTimeframe timeframe() {
            return null;
        }

        @Override
        public String state() {
            return "{}";
        }
    }
}
