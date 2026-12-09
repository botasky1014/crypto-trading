package com.cryptotrading.strategy.model.enums;

/** The built-in strategies (design.md 5.7.1); each has a row in {@code strategy_def}. */
public enum StrategyType {
    /** Moving average crossover: buy when the fast average crosses above the slow one, sell all below. */
    MA_CROSS,
    /** Grid: limit orders at equal steps between two prices. */
    GRID,
    /** Dollar-cost averaging: a market buy of a fixed amount at every interval. */
    DCA
}
