package com.cryptotrading.auditit.model;

import com.cryptotrading.common.core.error.ErrorCode;

public enum WalletErrorCode implements ErrorCode {
    NEGATIVE_AMOUNT(400);

    private final int httpStatus;

    WalletErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    @Override
    public int httpStatus() {
        return httpStatus;
    }
}
