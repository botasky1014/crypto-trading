package com.cryptotrading.risk.model.dto;

import com.cryptotrading.risk.model.enums.RiskRule;
import org.jspecify.annotations.Nullable;

/**
 * Outcome of a check: passed, or rejected by the first failing rule.
 *
 * @param message English detail for logs, never shown to users
 */
public record CheckResult(boolean passed, @Nullable RiskRule rule, String message) {

    private static final CheckResult PASSED = new CheckResult(true, null, "");

    public static CheckResult pass() {
        return PASSED;
    }

    public static CheckResult reject(RiskRule rule, String message) {
        return new CheckResult(false, rule, message);
    }
}
