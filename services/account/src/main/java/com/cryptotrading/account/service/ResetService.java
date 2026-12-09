package com.cryptotrading.account.service;

import com.cryptotrading.account.model.dto.ResetInfoResponse;
import com.cryptotrading.account.model.dto.ResetResponse;

/** Self-service reset (design.md 5.1.2, P6-T07). */
public interface ResetService {

    /**
     * Starts a reset that runs in the background; a running reset of the user is returned as it is. 429
     * RESET_TOO_SOON (with {@code nextAvailableAt}) within the reset interval, 409 ACCOUNT_NOT_OPENED before the
     * account was opened, 503 LEDGER_UNAVAILABLE when the balances cannot be read.
     */
    ResetResponse start(String userId);

    /** The latest reset of the user and when the next one is allowed. */
    ResetInfoResponse info(String userId);

    /** Continues the running resets nobody has worked on for a while (recovery job). */
    void resumeStuck();
}
