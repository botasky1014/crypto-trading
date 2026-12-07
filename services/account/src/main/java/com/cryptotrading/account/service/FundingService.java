package com.cryptotrading.account.service;

import com.cryptotrading.account.model.enums.FundingStatus;
import java.util.UUID;

/** The opening USD of a new user (design.md 5.1.1). */
public interface FundingService {

    /**
     * Asks ledger to open the user's account and stores the outcome. Never fails the caller: when ledger cannot be
     * reached the status stays PENDING and the next visit tries again.
     *
     * @return the user's funding status afterwards
     */
    FundingStatus provision(String userId);

    /**
     * An allocation of USD reached the user (ledger.events, P4-T06): a user waiting for PLATFORM funds is funded
     * now. Idempotent per event.
     *
     * @return {@code true} when the user's status changed to FUNDED
     */
    boolean onUsdAllocated(UUID eventId, String userId);
}
