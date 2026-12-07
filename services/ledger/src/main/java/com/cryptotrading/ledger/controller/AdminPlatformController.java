package com.cryptotrading.ledger.controller;

import com.cryptotrading.ledger.model.dto.PlatformOverview;
import com.cryptotrading.ledger.service.PlatformQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** The platform's funds for admins (design.md 7.1); role {@code admin} (common-web, /api/admin/**). */
@RestController
public class AdminPlatformController {

    private final PlatformQueryService platform;

    public AdminPlatformController(PlatformQueryService platform) {
        this.platform = platform;
    }

    /** PLATFORM's balances, what users hold, the openings left and the reconciliation state. */
    @GetMapping("/api/admin/platform")
    public PlatformOverview overview() {
        return platform.overview();
    }
}
