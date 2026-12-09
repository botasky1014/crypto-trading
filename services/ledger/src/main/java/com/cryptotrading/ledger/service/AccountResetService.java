package com.cryptotrading.ledger.service;

import com.cryptotrading.api.ledger.ResetAccountResponse;

/** The ledger part of an account reset (design.md 5.1.2, P6-T07). */
public interface AccountResetService {

    /**
     * Moves every non-USD balance left to PLATFORM (DUST), all USD back (RECLAIM) and allocates the opening USD
     * again, in one transaction; idempotent per {@code resetId}.
     *
     * @throws com.cryptotrading.common.core.error.BusinessException RESET_NOT_READY while anything is frozen,
     *     ACCOUNT_NOT_FOUND / INVALID_ACCOUNT
     */
    ResetAccountResponse reset(String userId, String resetId);
}
