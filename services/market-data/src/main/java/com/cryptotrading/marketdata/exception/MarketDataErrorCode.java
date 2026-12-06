package com.cryptotrading.marketdata.exception;

import com.cryptotrading.common.core.error.ErrorCode;

/** Business errors of market-data (Problem Details {@code code}, translated by the frontend). */
public enum MarketDataErrorCode implements ErrorCode {
    /** The symbol in the path is not a pair such as {@code BTC-USD}. */
    INVALID_SYMBOL(400),
    /** {@code tf} is not one of 1m, 5m, 15m, 1h, 1d. */
    INVALID_TIMEFRAME(400),
    /** {@code from} is not before {@code to}, or {@code limit} is out of range. */
    INVALID_TIME_RANGE(400),
    /** The pair is not a known asset. */
    SYMBOL_NOT_FOUND(404);

    private final int httpStatus;

    MarketDataErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    @Override
    public int httpStatus() {
        return httpStatus;
    }
}
