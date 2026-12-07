package com.cryptotrading.risk.service.impl;

import com.cryptotrading.risk.model.dto.PortfolioSnapshot;
import com.cryptotrading.risk.service.PortfolioService;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * Placeholder until the portfolio read model exists (P7-T02 replaces it and switches R06 / R07 on): no figures,
 * so R06 and R07 pass even if they are switched on.
 */
@Service
class UnavailablePortfolioService implements PortfolioService {

    @Override
    public Optional<PortfolioSnapshot> find(String userId) {
        return Optional.empty();
    }
}
