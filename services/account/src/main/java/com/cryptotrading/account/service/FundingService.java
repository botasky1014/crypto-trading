package com.cryptotrading.account.service;

import com.cryptotrading.account.model.enums.FundingStatus;

/** The opening USD of a new user (design.md 5.1.1). */
public interface FundingService {

    /**
     * Asks ledger to open the user's account and stores the outcome. Never fails the caller: when ledger cannot be
     * reached the status stays PENDING and the next visit tries again.
     *
     * @return the user's funding status afterwards
     */
    FundingStatus provision(String userId);
}
