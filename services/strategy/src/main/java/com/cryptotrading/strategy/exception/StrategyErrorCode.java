package com.cryptotrading.strategy.exception;

import com.cryptotrading.common.core.error.ErrorCode;

/** Business errors of strategy (codes are part of the API contract, never rename them). */
public enum StrategyErrorCode implements ErrorCode {
    /** No such instance of the signed-in user (also for other users' and deleted instances). */
    STRATEGY_NOT_FOUND(404),
    /** The parameters are not valid; {@code errors} lists them (field and rule). */
    INVALID_STRATEGY_PARAMS(400),
    /** The pair is unknown or not active. */
    SYMBOL_NOT_TRADABLE(400),
    /** A RUNNING instance cannot be edited or deleted; pause it first (user decision 2026-12-09). */
    STRATEGY_RUNNING(409),
    /** The user already runs {@code limit} instances (strategy.max-running-per-user). */
    STRATEGY_LIMIT_REACHED(409),
    /** The pair rules (Redis md:assets) could not be read; nothing was changed. */
    PAIR_RULES_UNAVAILABLE(503);

    private final int httpStatus;

    StrategyErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    @Override
    public int httpStatus() {
        return httpStatus;
    }
}
