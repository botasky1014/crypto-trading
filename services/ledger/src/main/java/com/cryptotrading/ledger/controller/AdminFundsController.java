package com.cryptotrading.ledger.controller;

import com.cryptotrading.common.web.security.CurrentUser;
import com.cryptotrading.ledger.model.dto.AllocateFundsRequest;
import com.cryptotrading.ledger.model.dto.AllocateFundsResponse;
import com.cryptotrading.ledger.service.AdminFundsService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Admin top-up of a user's USD (design.md 5.1.1 step 4, 7.1); role {@code admin} (common-web, /api/admin/**). */
@RestController
@RequestMapping("/api/admin/users")
public class AdminFundsController {

    private final AdminFundsService adminFunds;

    public AdminFundsController(AdminFundsService adminFunds) {
        this.adminFunds = adminFunds;
    }

    /**
     * Allocates USD from PLATFORM to the user. 400 VALIDATION_FAILED without amount or reason, 404 ACCOUNT_NOT_FOUND
     * for a user whose account was never opened, 409 INSUFFICIENT_PLATFORM_FUNDS when PLATFORM has too little USD.
     */
    @PostMapping("/{userId}/funds")
    public AllocateFundsResponse allocate(
            @PathVariable String userId, @Valid @RequestBody AllocateFundsRequest request) {
        return adminFunds.allocate(
                userId, request.amount(), request.reason(), CurrentUser.get().id());
    }
}
