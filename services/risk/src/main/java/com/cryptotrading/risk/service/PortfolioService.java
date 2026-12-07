package com.cryptotrading.risk.service;

import com.cryptotrading.risk.model.dto.PortfolioSnapshot;
import java.util.Optional;

/** The user's portfolio figures for R06 and R07 (portfolio read model of ledger, P7). */
public interface PortfolioService {

    /** Empty when the figures are not available; R06 and R07 then pass. */
    Optional<PortfolioSnapshot> find(String userId);
}
