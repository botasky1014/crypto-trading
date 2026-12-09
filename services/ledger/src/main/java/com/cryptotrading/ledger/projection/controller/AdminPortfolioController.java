package com.cryptotrading.ledger.projection.controller;

import com.cryptotrading.ledger.projection.model.dto.RebuildResult;
import com.cryptotrading.ledger.projection.service.PortfolioProjectionService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Rebuild of the portfolio read model (admin role, design.md 8.2). */
@RestController
public class AdminPortfolioController {

    private final PortfolioProjectionService projection;

    public AdminPortfolioController(PortfolioProjectionService projection) {
        this.projection = projection;
    }

    /**
     * Rebuilds positions and realized profit of every user from ledger_entry (the same balance changes the events
     * carried). Equity snapshots are kept. Blocks the projection's consumer while it runs.
     */
    @PostMapping("/api/admin/portfolio/rebuild")
    public RebuildResult rebuild() {
        return projection.rebuild();
    }
}
