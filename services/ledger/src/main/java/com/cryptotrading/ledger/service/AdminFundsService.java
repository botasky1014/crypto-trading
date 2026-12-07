package com.cryptotrading.ledger.service;

import com.cryptotrading.ledger.model.dto.AllocateFundsResponse;
import java.math.BigDecimal;

/** Admin top-up of a user's USD from PLATFORM (design.md 5.1.1 step 4, P4-T06). */
public interface AdminFundsService {

    /**
     * Allocates {@code amount} USD from PLATFORM to the user (an ALLOCATE posting with ref_type {@code ADMIN}).
     *
     * @param adminId the admin's Keycloak sub (ref_id of the posting)
     * @throws com.cryptotrading.common.core.error.BusinessException ACCOUNT_NOT_FOUND when ledger has no balances of
     *     the user, INVALID_ACCOUNT for PLATFORM, INSUFFICIENT_PLATFORM_FUNDS when PLATFORM has too little USD
     */
    AllocateFundsResponse allocate(String userId, BigDecimal amount, String reason, String adminId);
}
