package com.cryptotrading.risk.service;

import com.cryptotrading.risk.model.dto.PortfolioSnapshot;
import java.util.Optional;

/** The user's portfolio figures for R06 and R07 (portfolio read model of ledger, P7-T01 / P7-T02). */
public interface PortfolioService {

    /**
     * The figures from ledger's cache or, when it is missing, from ledger itself. Empty only from a stand-in without
     * figures (tests); R06 and R07 then pass.
     *
     * @throws PortfolioUnavailableException when neither the cache nor ledger has them
     */
    Optional<PortfolioSnapshot> find(String userId);
}
