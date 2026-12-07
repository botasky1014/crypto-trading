package com.cryptotrading.ledger.service;

import com.cryptotrading.ledger.model.dto.FreezeRequest;
import com.cryptotrading.ledger.model.dto.FreezeResponse;

/** The internal freeze API on top of {@link LedgerService} (design.md 5.3.2). */
public interface FreezeService {

    /** Freezes for the order, see {@link LedgerService#freeze}. */
    FreezeResponse freeze(FreezeRequest request);

    /** Releases the order's freeze, see {@link LedgerService#unfreeze}. */
    void release(long orderId);
}
