package com.cryptotrading.api.ledger;

import java.util.List;

/**
 * Result of {@code POST /internal/accounts/{userId}/reset}.
 *
 * @param fundingStatus FUNDED when the opening USD was allocated again, INSUFFICIENT_PLATFORM_FUNDS when PLATFORM
 *     had too little USD (the user keeps 0 USD; an admin tops up, decided 2026-12-09)
 * @param balances the user's balances after the reset, sorted by asset
 */
public record ResetAccountResponse(String userId, FundingStatus fundingStatus, List<BalanceResponse> balances) {

    public ResetAccountResponse {
        balances = List.copyOf(balances);
    }
}
