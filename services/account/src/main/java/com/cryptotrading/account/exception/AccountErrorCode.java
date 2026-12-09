package com.cryptotrading.account.exception;

import com.cryptotrading.common.core.error.ErrorCode;

/** Business errors of account (codes are part of the API contract, never rename them). */
public enum AccountErrorCode implements ErrorCode {
    /** The Data ID is not one of the business configs the admin API manages (P6-T05). */
    CONFIG_NOT_MANAGED(403),
    /** The new config content is not valid YAML, or a document of it is not a mapping. */
    INVALID_YAML(400),
    /** The user reset the account less than the reset interval (24 hours) ago; {@code nextAvailableAt} tells when. */
    RESET_TOO_SOON(429),
    /** The account was not opened yet (funding pending), so there is nothing to reset. */
    ACCOUNT_NOT_OPENED(409),
    /** ledger could not be reached to read the balances before a reset; nothing was started. */
    LEDGER_UNAVAILABLE(503),
    /** The config changed since it was read (its md5 differs, or it was created or deleted meanwhile). */
    CONFIG_CHANGED(409),
    /** Nacos could not be reached or refused the request; nothing was changed. */
    CONFIG_SERVICE_UNAVAILABLE(503);

    private final int httpStatus;

    AccountErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    @Override
    public int httpStatus() {
        return httpStatus;
    }
}
