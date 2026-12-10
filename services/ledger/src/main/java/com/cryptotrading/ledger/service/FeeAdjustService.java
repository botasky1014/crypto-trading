package com.cryptotrading.ledger.service;

import com.cryptotrading.ledger.model.dto.FeeAdjustResult;

/** Daily fee adjustment (design.md 5.4.5 step 2, P8-T09). */
public interface FeeAdjustService {

    /**
     * Compares the recent UTC days ({@code ledger.fee-adjust.*}) with Alpaca's {@code CFEE} activities and posts the
     * differences as PLATFORM FEE_ADJUST entries. One instance runs at a time (ShedLock); an instance that finds the
     * lock taken returns an empty result. Safe to run again: only what is left is posted.
     *
     * @throws IllegalStateException when no rate limit token was granted
     * @throws com.cryptotrading.alpaca.error.AlpacaException when Alpaca fails
     */
    FeeAdjustResult run();
}
