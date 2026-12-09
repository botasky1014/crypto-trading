package com.cryptotrading.ledger.projection.controller;

import com.cryptotrading.api.ledger.LedgerInternalApi;
import com.cryptotrading.api.ledger.PortfolioSummaryResponse;
import com.cryptotrading.ledger.projection.service.PortfolioQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@link LedgerInternalApi#portfolioSummary}: risk's fallback when {@code pf:summary:{userId}} is missing (P7-T02).
 * Scope {@code internal.ledger} (common-web).
 */
@RestController
public class InternalPortfolioController {

    private final PortfolioQueryService queries;

    public InternalPortfolioController(PortfolioQueryService queries) {
        this.queries = queries;
    }

    @GetMapping("/internal/portfolio/{userId}/summary")
    public PortfolioSummaryResponse summary(@PathVariable String userId) {
        return queries.summary(userId);
    }
}
