package com.cryptotrading.ledger.service;

import com.cryptotrading.ledger.model.dto.ProvisionResponse;

/** Opening user accounts (design.md 5.1.1). */
public interface ProvisionService {

    /**
     * Creates the user's balance rows and allocates the opening USD ({@code ledger.provision.amount}) from PLATFORM.
     * Idempotent: a user who got it already only gets the current balances back. When PLATFORM has too little USD,
     * nothing is allocated and the status says so; a later call tries again.
     *
     * @throws com.cryptotrading.common.core.error.BusinessException INVALID_ACCOUNT for PLATFORM's id
     */
    ProvisionResponse provision(String userId);
}
