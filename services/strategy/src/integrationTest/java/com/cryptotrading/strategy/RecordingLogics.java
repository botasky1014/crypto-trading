package com.cryptotrading.strategy;

import com.cryptotrading.strategy.model.dto.BarData;
import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.enums.BarTimeframe;
import com.cryptotrading.strategy.model.enums.StrategyType;
import com.cryptotrading.strategy.strategy.StrategyContext;
import com.cryptotrading.strategy.strategy.StrategyLogic;
import com.cryptotrading.strategy.strategy.StrategyLogicFactory;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Bean;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * A stand-in logic for MA_CROSS in the sharding tests: it records "start=close" of every 5-minute bar (a bar with the
 * same start replaces the entry) and snapshots that list. Registered as an extra source of the application (not
 * annotated, so component scanning of other tests never finds it).
 */
public class RecordingLogics {

    static final JsonMapper JSON = JsonMapper.builder().build();

    /** Replaces the real MA_CROSS logic (same bean name; the test allows bean definition overriding). */
    @Bean
    StrategyLogicFactory maCrossLogicFactory() {
        return new StrategyLogicFactory() {
            @Override
            public StrategyType type() {
                return StrategyType.MA_CROSS;
            }

            @Override
            public StrategyLogic create(RunningInstance instance, @Nullable String state, StrategyContext context) {
                return new Recording(state == null ? List.of() : parse(state));
            }
        };
    }

    static List<String> parse(String state) {
        return JSON.readValue(state, new TypeReference<List<String>>() {});
    }

    static final class Recording implements StrategyLogic {

        final List<String> seen;

        Recording(List<String> seen) {
            this.seen = new ArrayList<>(seen);
        }

        @Override
        public BarTimeframe timeframe() {
            return BarTimeframe.M5;
        }

        @Override
        public void onBar(BarData bar) {
            String prefix = bar.start() + "=";
            if (!seen.isEmpty() && seen.getLast().startsWith(prefix)) {
                seen.removeLast();
            }
            seen.add(prefix + bar.close().toPlainString());
        }

        @Override
        public String state() {
            return JSON.writeValueAsString(seen);
        }
    }
}
