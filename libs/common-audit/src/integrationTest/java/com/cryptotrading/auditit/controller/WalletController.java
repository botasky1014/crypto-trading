package com.cryptotrading.auditit.controller;

import com.cryptotrading.auditit.model.Wallet;
import com.cryptotrading.auditit.service.WalletService;
import com.cryptotrading.common.web.security.CurrentUser;
import java.math.BigDecimal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class WalletController {

    private final WalletService wallets;

    WalletController(WalletService wallets) {
        this.wallets = wallets;
    }

    /** Admin only (common-web: /api/admin/** needs role admin). */
    @PostMapping("/api/admin/wallets/{id}/deposit")
    Wallet adminDeposit(@PathVariable long id, @RequestParam BigDecimal amount, @RequestParam String reason) {
        return wallets.deposit(id, amount, reason);
    }

    @PostMapping("/api/wallets/{id}/deposit")
    Wallet deposit(@PathVariable long id, @RequestParam BigDecimal amount) {
        return wallets.depositOwnWallet(id, amount, CurrentUser.get().id());
    }
}
