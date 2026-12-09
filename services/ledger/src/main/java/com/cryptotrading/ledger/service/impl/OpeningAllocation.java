package com.cryptotrading.ledger.service.impl;

import com.cryptotrading.common.audit.Audited;
import com.cryptotrading.ledger.model.dto.PostingResult;
import com.cryptotrading.ledger.service.LedgerService;
import java.math.BigDecimal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The allocation of account opening (and again after a reset), on its own so only an opening that allocates is audited (FUNDS_ALLOCATE for
 * the user, decided 2026-12-09, P6-T04). Runs in the provisioning transaction, under its row locks.
 */
@Service
public class OpeningAllocation {

    private final LedgerService ledger;

    public OpeningAllocation(LedgerService ledger) {
        this.ledger = ledger;
    }

    @Transactional
    @Audited(
            action = "FUNDS_ALLOCATE",
            resourceType = LedgerSnapshots.BALANCE,
            resourceId = "#userId",
            onBehalfOf = "#userId",
            reason = "'account opening'")
    public PostingResult allocate(String userId, BigDecimal amount) {
        return ledger.allocate(userId, amount, ProvisionServiceImpl.REF_PROVISION, userId);
    }

    /** The opening USD again after an account reset (P6-T07), in the reset's transaction. */
    @Transactional
    @Audited(
            action = "FUNDS_ALLOCATE",
            resourceType = LedgerSnapshots.BALANCE,
            resourceId = "#userId",
            onBehalfOf = "#userId",
            reason = "'account reset ' + #resetId")
    public PostingResult allocateAfterReset(String userId, BigDecimal amount, String resetId) {
        return ledger.allocate(userId, amount, AccountResetServiceImpl.REF_RESET, resetId);
    }
}
