package com.cryptotrading.ledger.model.dto;

import com.cryptotrading.api.ledger.BalanceResponse;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Result of an admin top-up.
 *
 * @param txId the ALLOCATE posting
 * @param balances the user's balances afterwards, by asset
 */
public record AllocateFundsResponse(
        String userId, String asset, BigDecimal amount, UUID txId, List<BalanceResponse> balances) {

    public AllocateFundsResponse {
        balances = List.copyOf(balances);
    }
}
