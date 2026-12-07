package com.cryptotrading.order.exception;

import com.cryptotrading.common.core.error.ErrorCode;

/** Error codes of order's API (Problem Details {@code code}, translated by the frontend). */
public enum OrderErrorCode implements ErrorCode {
    /** The order request is not a valid market or limit order (fields missing, not allowed or not positive). */
    INVALID_ORDER(400),
    /** No order with this id for the user. */
    ORDER_NOT_FOUND(404);

    private final int httpStatus;

    OrderErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    @Override
    public int httpStatus() {
        return httpStatus;
    }
}
