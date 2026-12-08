package com.cryptotrading.order.exception;

import com.cryptotrading.common.core.error.ErrorCode;

/** Error codes of order's API (Problem Details {@code code}, translated by the frontend). */
public enum OrderErrorCode implements ErrorCode {
    /** The order request is not a valid market or limit order (fields missing, not allowed or not positive). */
    INVALID_ORDER(400),
    /** No order with this id for the user. */
    ORDER_NOT_FOUND(404),
    /**
     * The order cannot be canceled in its status: not at Alpaca yet or in flight (NEW, FUNDS_FROZEN, SUBMITTING,
     * UNKNOWN; cancel again once it is ACCEPTED) or already final (decided 2026-12-08, P5-T08).
     */
    ORDER_NOT_CANCELABLE(409);

    private final int httpStatus;

    OrderErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    @Override
    public int httpStatus() {
        return httpStatus;
    }
}
