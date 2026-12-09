package com.cryptotrading.strategy.strategy;

import com.cryptotrading.common.core.money.Decimals;
import java.math.BigDecimal;
import tools.jackson.databind.JsonNode;

/** Parameters of a grid instance (validated by {@link StrategyParams} before the instance can run). */
record GridParams(BigDecimal lowerPrice, BigDecimal upperPrice, int gridCount, BigDecimal qtyPerGrid) {

    static GridParams of(JsonNode params) {
        return new GridParams(
                new BigDecimal(params.path("lowerPrice").asString()),
                new BigDecimal(params.path("upperPrice").asString()),
                params.path("gridCount").asInt(),
                new BigDecimal(params.path("qtyPerGrid").asString()));
    }

    /** The same grid (decimals compared by value). */
    boolean sameAs(GridParams other) {
        return gridCount == other.gridCount
                && Decimals.eq(lowerPrice, other.lowerPrice)
                && Decimals.eq(upperPrice, other.upperPrice)
                && Decimals.eq(qtyPerGrid, other.qtyPerGrid);
    }

    boolean contains(BigDecimal price) {
        return !Decimals.lt(price, lowerPrice) && !Decimals.gt(price, upperPrice);
    }
}
