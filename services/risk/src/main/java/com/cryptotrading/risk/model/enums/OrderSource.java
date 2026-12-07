package com.cryptotrading.risk.model.enums;

/** Who placed the order; {@link #RESET} orders (design.md 5.8) only go through R01-R03. */
public enum OrderSource {
    MANUAL,
    STRATEGY,
    RESET
}
