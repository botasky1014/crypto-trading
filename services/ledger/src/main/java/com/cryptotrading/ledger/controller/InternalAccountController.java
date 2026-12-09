package com.cryptotrading.ledger.controller;

import com.cryptotrading.api.ledger.BalanceResponse;
import com.cryptotrading.api.ledger.ProvisionResponse;
import com.cryptotrading.api.ledger.ResetAccountRequest;
import com.cryptotrading.api.ledger.ResetAccountResponse;
import com.cryptotrading.common.audit.AuditContext;
import com.cryptotrading.ledger.service.AccountResetService;
import com.cryptotrading.ledger.service.BalanceQueryService;
import com.cryptotrading.ledger.service.ProvisionService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Accounts for account (design.md 7.2): service clients with scope {@code internal.ledger} only (common-web); the
 * gateway never routes {@code /internal}.
 */
@RestController
@RequestMapping("/internal/accounts")
public class InternalAccountController {

    private final ProvisionService provisionService;
    private final AccountResetService resetService;
    private final BalanceQueryService balanceQueries;

    public InternalAccountController(
            ProvisionService provisionService, AccountResetService resetService, BalanceQueryService balanceQueries) {
        this.provisionService = provisionService;
        this.resetService = resetService;
        this.balanceQueries = balanceQueries;
    }

    /** Opens the user's account (design.md 5.1.1). Idempotent; 200 with the funding status in every case. */
    @PostMapping("/{userId}/provision")
    public ProvisionResponse provision(@PathVariable String userId) {
        return provisionService.provision(userId);
    }

    /** The user's balances (account reads them during a reset, P6-T07); empty for an account never opened. */
    @GetMapping("/{userId}/balances")
    public List<BalanceResponse> balances(@PathVariable String userId) {
        return balanceQueries.balances(userId);
    }

    /**
     * The ledger part of an account reset (design.md 5.1.2, P6-T07); idempotent per reset id. 409 RESET_NOT_READY
     * while anything is frozen. Recorded on behalf of the user (FUNDS_DUST, FUNDS_RECLAIM, FUNDS_ALLOCATE).
     */
    @PostMapping("/{userId}/reset")
    public ResetAccountResponse reset(@PathVariable String userId, @Valid @RequestBody ResetAccountRequest request) {
        return AuditContext.callOnBehalfOf(userId, () -> resetService.reset(userId, request.resetId()));
    }
}
