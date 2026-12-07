package com.cryptotrading.ledger.model.dto;

import java.util.List;
import java.util.UUID;

/**
 * A written posting.
 *
 * @param txId the entries' tx_id
 * @param changes the changed balances, sorted by user and asset
 */
public record PostingResult(UUID txId, List<BalanceChange> changes) {

    public PostingResult {
        changes = List.copyOf(changes);
    }
}
