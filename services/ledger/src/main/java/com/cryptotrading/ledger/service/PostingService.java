package com.cryptotrading.ledger.service;

import com.cryptotrading.ledger.model.dto.Posting;
import com.cryptotrading.ledger.model.dto.PostingResult;

/**
 * The core of the ledger (design.md 5.4.1): writes one posting atomically. All balance changes go through here.
 */
public interface PostingService {

    /**
     * In one transaction (joins the caller's): checks that the legs sum to 0 per asset, changes the balances with
     * conditional updates (no balance may go negative), appends the entries with one new tx_id and stores a
     * {@code BalanceChanged} event per changed balance in the outbox (topic ledger.events, key = userId).
     *
     * @throws com.cryptotrading.common.core.error.BusinessException {@code UNBALANCED_POSTING}, {@code
     *     INVALID_AMOUNT}, {@code INSUFFICIENT_BALANCE} or {@code INSUFFICIENT_PLATFORM_FUNDS}; the transaction is
     *     rolled back
     */
    PostingResult post(Posting posting);
}
