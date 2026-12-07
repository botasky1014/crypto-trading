package com.cryptotrading.order.model.dto;

import org.jspecify.annotations.Nullable;

/**
 * Answer of risk: passed, rejected by {@code rule}, or not available (no answer in time, risk down).
 *
 * @param message risk's English detail, for logs only
 */
public record RiskVerdict(Outcome outcome, @Nullable String rule, String message) {

    public enum Outcome {
        PASSED,
        REJECTED,
        UNAVAILABLE
    }
}
