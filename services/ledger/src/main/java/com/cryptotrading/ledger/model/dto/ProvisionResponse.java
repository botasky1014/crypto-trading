package com.cryptotrading.ledger.model.dto;

import com.cryptotrading.ledger.model.enums.FundingStatus;
import java.util.List;

/**
 * Result of {@code POST /internal/accounts/{userId}/provision}.
 *
 * @param fundingStatus FUNDED, or INSUFFICIENT_PLATFORM_FUNDS (the call may be repeated later)
 * @param newlyFunded {@code true} only for the call that allocated the opening USD
 * @param balances the user's balances after the call, sorted by asset
 */
public record ProvisionResponse(
        String userId, FundingStatus fundingStatus, boolean newlyFunded, List<BalanceResponse> balances) {

    public ProvisionResponse {
        balances = List.copyOf(balances);
    }
}
