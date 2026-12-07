package com.cryptotrading.order.model.enums;

/** Who placed the order: a user, a strategy, or the account reset (design.md 5.8). */
public enum OrderSource {
    MANUAL,
    STRATEGY,
    RESET
}
