package com.cryptotrading.strategy.strategy;

import com.cryptotrading.strategy.model.enums.BarTimeframe;
import java.math.BigDecimal;
import tools.jackson.databind.JsonNode;

/** Parameters of a MA_CROSS instance (validated by the schema and {@link StrategyParams} on create / update). */
record MaCrossParams(BarTimeframe timeframe, int fastPeriod, int slowPeriod, BigDecimal amount) {

    static MaCrossParams of(JsonNode params) {
        String code = params.path("timeframe").asString();
        return new MaCrossParams(
                BarTimeframe.fromCode(code).orElseThrow(() -> new IllegalArgumentException("timeframe " + code)),
                params.path("fastPeriod").asInt(),
                params.path("slowPeriod").asInt(),
                new BigDecimal(params.path("amount").asString()));
    }

    /** What the collected bars depend on: a change drops them (the amount does not matter). */
    String barKey() {
        return timeframe.code() + "/" + fastPeriod + "/" + slowPeriod;
    }
}
