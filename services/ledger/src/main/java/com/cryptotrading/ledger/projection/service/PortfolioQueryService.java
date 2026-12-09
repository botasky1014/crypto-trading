package com.cryptotrading.ledger.projection.service;

import com.cryptotrading.api.ledger.PortfolioSummaryResponse;
import com.cryptotrading.ledger.projection.model.dto.EquityCurveResponse;
import com.cryptotrading.ledger.projection.model.dto.PortfolioResponse;
import java.time.Instant;

/** Reads of the portfolio read model, valued at market-data's last prices (design.md 5.4.7). */
public interface PortfolioQueryService {

    /** The user's holdings and profit; also refreshes {@code pf:summary:{userId}}. */
    PortfolioResponse portfolio(String userId);

    /** Figures for risk R06 / R07; also refreshes {@code pf:summary:{userId}}. */
    PortfolioSummaryResponse summary(String userId);

    /** Hourly equity of the last {@code range} (1d, 7d, 30d) and the current equity. */
    EquityCurveResponse equity(String userId, String range);

    /**
     * Stores one equity snapshot per user with a holding, taken at {@code hour}; a second run of the same hour changes
     * nothing. Returns how many were written.
     */
    int snapshotAll(Instant hour);
}
