package com.cryptotrading.ledger.projection.controller;

import com.cryptotrading.common.web.security.CurrentUser;
import com.cryptotrading.ledger.projection.model.dto.EquityCurveResponse;
import com.cryptotrading.ledger.projection.model.dto.PortfolioResponse;
import com.cryptotrading.ledger.projection.service.PortfolioQueryService;
import jakarta.validation.constraints.Pattern;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in user's portfolio (design.md 5.4.7, 7.1): read model only, always the token's user. */
@RestController
public class PortfolioController {

    private final PortfolioQueryService queries;

    public PortfolioController(PortfolioQueryService queries) {
        this.queries = queries;
    }

    /** Holdings with average cost, last price, value, share and unrealized profit; realized profit today and total. */
    @GetMapping("/api/portfolio")
    public PortfolioResponse portfolio() {
        return queries.portfolio(CurrentUser.get().id());
    }

    /** Hourly equity snapshots of the range and the current equity. 400 VALIDATION_FAILED for another range. */
    @GetMapping("/api/portfolio/equity")
    public EquityCurveResponse equity(@RequestParam(defaultValue = "7d") @Pattern(regexp = "1d|7d|30d") String range) {
        return queries.equity(CurrentUser.get().id(), range);
    }
}
