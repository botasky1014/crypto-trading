package com.cryptotrading.ledger.service;

import com.cryptotrading.ledger.model.dto.PlatformInitResult;

/** The PLATFORM account (design.md 3.1): money of the Alpaca account not allocated to any user. */
public interface PlatformService {

    /**
     * Writes PLATFORM's opening balance from the Alpaca account (cash and every position) when PLATFORM has no
     * balance row yet; otherwise changes nothing (design.md 5.4.6). Callers run it under a ShedLock lock, so only
     * one instance tries at a time.
     */
    PlatformInitResult initializeFromAlpaca();
}
