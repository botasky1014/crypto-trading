package com.cryptotrading.strategy.strategy;

import java.math.BigDecimal;
import java.time.Duration;
import tools.jackson.databind.JsonNode;

/** Parameters of a DCA instance (validated by the schema and {@link StrategyParams} on create, update and start). */
record DcaParams(String interval, Duration length, BigDecimal amount) {

    static DcaParams of(JsonNode params) {
        String interval = params.path("interval").asString();
        Duration length = switch (interval) {
            case "1h" -> Duration.ofHours(1);
            case "1d" -> Duration.ofDays(1);
            case "1w" -> Duration.ofDays(7);
            default -> throw new IllegalArgumentException("DCA interval " + interval);
        };
        return new DcaParams(
                interval, length, new BigDecimal(params.path("amount").asString()));
    }
}
