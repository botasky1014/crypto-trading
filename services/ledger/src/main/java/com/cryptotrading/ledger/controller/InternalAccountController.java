package com.cryptotrading.ledger.controller;

import com.cryptotrading.ledger.model.dto.ProvisionResponse;
import com.cryptotrading.ledger.service.ProvisionService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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

    public InternalAccountController(ProvisionService provisionService) {
        this.provisionService = provisionService;
    }

    /** Opens the user's account (design.md 5.1.1). Idempotent; 200 with the funding status in every case. */
    @PostMapping("/{userId}/provision")
    public ProvisionResponse provision(@PathVariable String userId) {
        return provisionService.provision(userId);
    }
}
